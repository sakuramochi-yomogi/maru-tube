package jp.maruclaude.marutube

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.HttpResponseException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * NewPipeExtractor への唯一の入口。
 * Extractorの型はこのファイルの外に出さず、自前データ型 (VideoItem / VideoDetail) に変換する。
 */
object YouTubeRepository {

    /**
     * 既定のUser-Agent。Extractor通信でヘッダー指定が無い場合と、
     * 発行クライアント不明のストリーム再生で共通に使う。
     */
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    /**
     * ストリームURLの発行クライアント (クエリの c=) に合わせたUser-Agent。
     *
     * googlevideoのURLは発行したInnerTubeクライアントに紐付くことがあり、
     * 違うUAで取得すると403になる場合がある。0.4実機では分離型URLの初回取得が
     * 403になり、再取得後に再生できた。ExtractorはVisionOSクライアントで
     * ストリームURLを取得する経路を持つため、そのURLではExtractor自身が使う
     * VisionOS用UAを再生側でも使う。それ以外は既定UA。
     * 戻り値は (User-Agent, 診断ログ用の種別名)。
     */
    fun userAgentForStreamUrl(url: String?): Pair<String, String> {
        val client = safeQueryParam(url, "c")
        val isVisionOs = client.equals("VISIONOS", ignoreCase = true) ||
            (!url.isNullOrBlank() && runCatching {
                YoutubeParsingHelper.isVisionOsStreamingUrl(url)
            }.getOrDefault(false))
        return if (isVisionOs) {
            YoutubeParsingHelper.getVisionOsUserAgent(Localization("ja", "JP")) to "VISIONOS"
        } else {
            USER_AGENT to "default"
        }
    }

    /** URLクエリから安全なパラメータだけを取り出す (診断用。トークン類は対象外)。 */
    fun safeQueryParam(url: String?, name: String): String? {
        if (url.isNullOrBlank() || name !in setOf("c", "itag", "mime", "source")) return null
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val key = pair.substringBefore('=')
            if (key == name) {
                return java.net.URLDecoder.decode(
                    pair.substringAfter('=', ""), "UTF-8"
                ).takeIf { it.isNotBlank() }?.take(64)
            }
        }
        return null
    }

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .cookieJar(InMemoryCookieJar())
        .build()

    @Volatile
    private var initialized = false

    @Synchronized
    fun init() {
        if (initialized) return
        NewPipe.init(OkHttpDownloader(), Localization("ja", "JP"), ContentCountry("JP"))
        initialized = true
    }

    /** 結果はメインスレッドで返す。error が非nullなら失敗 (短い日本語+例外種別)。 */
    fun search(query: String, callback: (items: List<VideoItem>, error: AppError?) -> Unit) {
        DiagLog.log("search", "開始 (キーワード${query.length}文字)")
        executor.execute {
            val result = runCatching { searchBlocking(query) }
            result.fold(
                onSuccess = { DiagLog.log("search", "成功 ${it.size}件") },
                onFailure = {
                    DiagLog.log("search", "失敗 ${it.javaClass.simpleName}: ${it.message}")
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it, null) },
                    onFailure = { callback(emptyList(), describeError(it)) },
                )
            }
        }
    }

    fun video(
        url: String,
        quality: Quality = Quality.P720,
        callback: (detail: VideoDetail?, error: AppError?) -> Unit,
    ) {
        DiagLog.log("video", "情報取得開始 host=${DiagLog.hostOf(url)} 画質設定=${quality.label}")
        executor.execute {
            val result = runCatching { videoBlocking(url, quality) }
            result.fold(
                onSuccess = {
                    DiagLog.log(
                        "video",
                        "情報取得成功 方式=${it.playbackKind} 画質=${it.streamLabel}" +
                            " ${it.width}x${it.height} live=${it.isLive}" +
                            " streamHost=${DiagLog.hostOf(it.streamUrl)}" +
                            (it.audioUrl?.let { a -> " audioHost=${DiagLog.hostOf(a)}" } ?: "")
                    )
                },
                onFailure = {
                    DiagLog.log("video", "情報取得失敗 ${it.javaClass.simpleName}: ${it.message}")
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it, null) },
                    onFailure = { callback(null, describeError(it)) },
                )
            }
        }
    }

    /** YouTubeプレイリスト読み込み。名前と動画一覧を返す。 */
    fun playlist(
        url: String,
        callback: (name: String?, items: List<VideoItem>, error: AppError?) -> Unit,
    ) {
        DiagLog.log("playlist", "読み込み開始 host=${DiagLog.hostOf(url)}")
        executor.execute {
            val result = runCatching {
                init()
                val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
                val items = info.relatedItems.map { toVideoItem(it) }
                (info.name ?: "プレイリスト") to items
            }
            result.fold(
                onSuccess = { DiagLog.log("playlist", "読み込み成功 ${it.second.size}件") },
                onFailure = {
                    DiagLog.log("playlist", "読み込み失敗 ${it.javaClass.simpleName}: ${it.message}")
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it.first, it.second, null) },
                    onFailure = { callback(null, emptyList(), describeError(it)) },
                )
            }
        }
    }

    private fun toVideoItem(item: StreamInfoItem): VideoItem = VideoItem(
        url = item.url,
        title = item.name ?: "(タイトルなし)",
        uploader = item.uploaderName ?: "",
        durationSec = item.duration,
        thumbnailUrl = pickThumbnail(item.thumbnails.map { it.url to it.width }),
        isLive = item.streamType == StreamType.LIVE_STREAM ||
            item.streamType == StreamType.AUDIO_LIVE_STREAM,
        isShort = item.isShortFormContent,
    )

    private fun searchBlocking(query: String): List<VideoItem> {
        init()
        val extractor = ServiceList.YouTube.getSearchExtractor(
            query,
            listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
            "",
        )
        // SearchInfo.getInfo は取得失敗を errors に飲み込んで空リストを返すことがあるため、
        // 先に fetchPage して通信エラーを例外として表面化させる。
        extractor.fetchPage()
        val info = SearchInfo.getInfo(extractor)
        val items = info.relatedItems.filterIsInstance<StreamInfoItem>().map { toVideoItem(it) }
        if (items.isEmpty()) {
            val firstError = info.errors.firstOrNull()
            if (firstError != null) throw firstError
            throw ExtractionException("検索結果が0件でした")
        }
        return items
    }

    private fun videoBlocking(url: String, quality: Quality): VideoDetail {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val isLive = info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM ||
            info.streamType == StreamType.POST_LIVE_STREAM
        logStreamInventory(info, isLive)

        // 選択優先順位 (0.4):
        // ライブはHLS → 一体型URL → 分離型(映像+音声を合体) → DASH → HLS。
        // 0.3までは deliveryMethod==PROGRESSIVE_HTTP の一体型だけを見ていたため、
        // それが返らない動画ではHLSに落ちてMediaPlayerで細切れ再生になっていた。
        // ここでは「URLとして直接開けるか」を主条件にし、除外理由は在庫ログに残す。
        if (isLive && !info.hlsUrl.isNullOrBlank()) {
            return detail(info, url, info.hlsUrl, null, PlaybackKind.HLS, "HLS", 0, 0, true)
        }

        // Musicモード: 音声のみ設定なら音声ストリームだけを選ぶ (ライブは上のHLS優先)
        if (quality == Quality.AUDIO) {
            val audioOnly = chooseAudio(info.audioStreams)
            if (audioOnly != null) {
                val label = "音声のみ"
                DiagLog.log(
                    "video",
                    "選択方式=AUDIO_ONLY label=$label itag=${audioOnly.itag}" +
                        " format=${audioOnly.format} delivery=${audioOnly.deliveryMethod}" +
                        " codec=${audioOnly.codec ?: "不明"} bitrate=${audioOnly.averageBitrate}" +
                        " host=${DiagLog.hostOf(audioOnly.url)}" +
                        " client=${safeQueryParam(audioOnly.url, "c") ?: "不明"}" +
                        " ua=${userAgentForStreamUrl(audioOnly.url).second}"
                )
                return detail(
                    info, url, audioOnly.url!!, null, PlaybackKind.AUDIO_ONLY, label,
                    0, 0, isLive, audioOnly.format?.mimeType, null,
                    streamItag = audioOnly.itag,
                )
            }
            DiagLog.log("video", "音声のみ設定だが音声ストリームが無いため通常選択へ")
        }

        chooseMuxed(info.videoStreams, quality.maxHeight)?.let { chosen ->
            val label = resolutionLabel(chosen) + " 一体型"
            DiagLog.log(
                "video",
                "選択方式=PROGRESSIVE label=$label itag=${chosen.itag}" +
                    " format=${chosen.format} delivery=${chosen.deliveryMethod}" +
                    " codec=${chosen.codec ?: "不明"} host=${DiagLog.hostOf(chosen.url)}" +
                    " client=${safeQueryParam(chosen.url, "c") ?: "不明"}" +
                    " ua=${userAgentForStreamUrl(chosen.url).second}"
            )
            return detail(
                info, url, chosen.url!!, null, PlaybackKind.PROGRESSIVE, label,
                chosen.width, chosen.height, isLive, chosen.format?.mimeType, null,
                streamItag = chosen.itag,
            )
        }

        val videoOnly = chooseVideoOnly(info.videoOnlyStreams, quality.maxHeight)
        val audio = chooseAudio(info.audioStreams)
        if (videoOnly != null && audio != null) {
            val label = resolutionLabel(videoOnly) + " 分離型"
            DiagLog.log(
                "video",
                "選択方式=MERGED label=$label videoItag=${videoOnly.itag}" +
                    " format=${videoOnly.format} delivery=${videoOnly.deliveryMethod}" +
                    " codec=${videoOnly.codec ?: "不明"} host=${DiagLog.hostOf(videoOnly.url)}" +
                    " client=${safeQueryParam(videoOnly.url, "c") ?: "不明"}" +
                    " ua=${userAgentForStreamUrl(videoOnly.url).second}" +
                    " / audioItag=${audio.itag} format=${audio.format}" +
                    " delivery=${audio.deliveryMethod} codec=${audio.codec ?: "不明"}" +
                    " bitrate=${audio.averageBitrate} host=${DiagLog.hostOf(audio.url)}" +
                    " client=${safeQueryParam(audio.url, "c") ?: "不明"}" +
                    " ua=${userAgentForStreamUrl(audio.url).second}"
            )
            return detail(
                info, url, videoOnly.url!!, audio.url!!, PlaybackKind.MERGED, label,
                videoOnly.width, videoOnly.height, isLive,
                videoOnly.format?.mimeType, audio.format?.mimeType,
                streamItag = videoOnly.itag, audioItag = audio.itag,
            )
        }

        if (!info.dashMpdUrl.isNullOrBlank()) {
            DiagLog.log(
                "video",
                "選択方式=DASH host=${DiagLog.hostOf(info.dashMpdUrl)}" +
                    " (一体型/分離型の直接URLなし)"
            )
            return detail(info, url, info.dashMpdUrl, null, PlaybackKind.DASH, "DASH", 0, 0, isLive)
        }
        if (!info.hlsUrl.isNullOrBlank()) {
            DiagLog.log(
                "video",
                "選択方式=HLS host=${DiagLog.hostOf(info.hlsUrl)}" +
                    " (一体型/分離型/DASHなし。最後のフォールバック)"
            )
            return detail(info, url, info.hlsUrl, null, PlaybackKind.HLS, "HLS", 0, 0, isLive)
        }

        throw ExtractionException(
            "再生できるストリームがありません" +
                " (一体型${info.videoStreams.size}件/分離映像${info.videoOnlyStreams.size}件" +
                "/音声${info.audioStreams.size}件, 種別=${info.streamType})"
        )
    }

    private fun detail(
        info: StreamInfo,
        fallbackUrl: String,
        streamUrl: String,
        audioUrl: String?,
        kind: PlaybackKind,
        label: String,
        width: Int,
        height: Int,
        isLive: Boolean,
        streamMimeType: String? = null,
        audioMimeType: String? = null,
        streamItag: Int? = null,
        audioItag: Int? = null,
    ): VideoDetail = VideoDetail(
        url = info.url ?: fallbackUrl,
        title = info.name ?: "(タイトルなし)",
        uploader = info.uploaderName ?: "",
        durationSec = info.duration,
        thumbnailUrl = pickThumbnail(info.thumbnails.map { it.url to it.width }),
        streamUrl = streamUrl,
        audioUrl = audioUrl,
        playbackKind = kind,
        streamLabel = label,
        width = width,
        height = height,
        isLive = isLive,
        streamMimeType = streamMimeType,
        audioMimeType = audioMimeType,
        streamItag = streamItag,
        audioItag = audioItag,
        related = runCatching {
            info.relatedItems.filterIsInstance<StreamInfoItem>().map { toVideoItem(it) }
        }.getOrDefault(emptyList()),
    )

    /**
     * 直接URLとして開ける候補か。SABRのようにURLではなく内容/マニフェストで
     * 渡されるもの、TORRENT/SS、プレイリストURL (.mpd/.m3u8) はここでは除外する。
     * deliveryMethod=DASHでもURL自体がgooglevideoの直接URLなら候補にする
     * (分離型はExoPlayerのProgressiveMediaSourceで合体再生する)。
     */
    private fun isDirectUrl(stream: Stream): Boolean {
        val url = stream.url ?: return false
        if (!stream.isUrl || !(url.startsWith("https://") || url.startsWith("http://"))) return false
        if (stream.deliveryMethod == DeliveryMethod.TORRENT ||
            stream.deliveryMethod == DeliveryMethod.SS ||
            stream.deliveryMethod == DeliveryMethod.HLS
        ) return false
        val path = url.substringBefore('?').lowercase()
        return !path.endsWith(".mpd") && !path.endsWith(".m3u8")
    }

    private fun codecFamily(codec: String?): String {
        val c = codec?.lowercase().orEmpty()
        return when {
            c.startsWith("avc") || c.contains("h264") -> "avc"
            c.startsWith("vp9") || c.startsWith("vp09") -> "vp9"
            c.startsWith("av01") || c.contains("av1") -> "av01"
            c.startsWith("mp4a") || c.contains("aac") -> "aac"
            c.contains("opus") -> "opus"
            c.isBlank() -> "不明"
            else -> c.substringBefore('.')
        }
    }

    private fun resolutionLabel(stream: VideoStream): String =
        if (stream.height > 0) "${stream.height}p"
        else stream.resolution?.takeIf { it.isNotBlank() } ?: "画質不明"

    /** 一体型: 直接URLで、MP4/WebM/3GPP。720p以下で最大の高さを優先。 */
    private fun chooseMuxed(streams: List<VideoStream>, maxHeight: Int = 720): VideoStream? {
        val candidates = streams.filter {
            isDirectUrl(it) && it.format in setOf(
                MediaFormat.MPEG_4, MediaFormat.WEBM, MediaFormat.v3GPP,
            )
        }
        if (candidates.isEmpty()) return null
        fun formatRank(s: VideoStream) = when (s.format) {
            MediaFormat.MPEG_4 -> 0
            MediaFormat.WEBM -> 1
            else -> 2
        }
        fun codecRank(s: VideoStream) = when (codecFamily(s.codec)) {
            "avc" -> 0
            "vp9" -> 1
            "av01" -> 2
            else -> 3
        }
        val withinCap = candidates.filter { it.height in 1..maxHeight }
        return if (withinCap.isNotEmpty()) {
            withinCap.sortedWith(
                compareByDescending<VideoStream> { it.height }
                    .thenBy { formatRank(it) }
                    .thenBy { codecRank(it) }
                    .thenByDescending { it.bitrate }
            ).first()
        } else {
            candidates.sortedWith(
                compareBy<VideoStream> { if (it.height > 0) it.height else Int.MAX_VALUE }
                    .thenBy { formatRank(it) }
                    .thenBy { codecRank(it) }
            ).first()
        }
    }

    /**
     * 分離映像: 720p上限、H.264優先。ただし低解像度AVCより高解像度VP9が
     * 明らかに良い場合はそちらを選ぶよう、コーデックに高さ換算のペナルティを付ける。
     */
    private fun chooseVideoOnly(streams: List<VideoStream>, maxHeight: Int = 720): VideoStream? {
        val candidates = streams.filter {
            isDirectUrl(it) && it.height in 1..maxHeight &&
                it.format in setOf(MediaFormat.MPEG_4, MediaFormat.WEBM)
        }
        if (candidates.isEmpty()) {
            // 上限以下の分離映像が無い場合は、直接URLのうち最も低い画質で妥協する
            val fallback = streams.filter {
                isDirectUrl(it) && it.height > 0 &&
                    it.format in setOf(MediaFormat.MPEG_4, MediaFormat.WEBM)
            }.minByOrNull { it.height }
            if (fallback != null) {
                DiagLog.log("video", "上限${maxHeight}p以下の分離映像が無いため${fallback.height}pで妥協")
            }
            return fallback
        }
        fun codecPenalty(s: VideoStream) = when (codecFamily(s.codec)) {
            "avc" -> 0
            "vp9" -> 240
            "av01" -> 420
            else -> 540
        }
        return candidates.sortedWith(
            compareByDescending<VideoStream> { it.height - codecPenalty(it) }
                .thenByDescending { it.height }
                .thenBy { if (it.fps in 1..30) 0 else 1 }
                .thenByDescending { it.bitrate }
        ).first()
    }

    /** 分離音声: 原音トラック優先、AAC/m4a優先、192kbps以下で最大。 */
    private fun chooseAudio(streams: List<AudioStream>): AudioStream? {
        val candidates = streams.filter {
            isDirectUrl(it) && it.format in setOf(
                MediaFormat.M4A, MediaFormat.MP3, MediaFormat.WEBMA_OPUS,
                MediaFormat.WEBMA, MediaFormat.OPUS, MediaFormat.OGG,
            )
        }
        if (candidates.isEmpty()) return null
        fun trackRank(s: AudioStream) = when (s.audioTrackType) {
            AudioTrackType.ORIGINAL, null -> 0
            AudioTrackType.SECONDARY -> 1
            AudioTrackType.DUBBED -> 2
            AudioTrackType.DESCRIPTIVE -> 3
        }
        fun formatRank(s: AudioStream) = when {
            s.format == MediaFormat.M4A || codecFamily(s.codec) == "aac" -> 0
            s.format == MediaFormat.MP3 -> 1
            codecFamily(s.codec) == "opus" -> 2
            else -> 3
        }
        fun bitrate(s: AudioStream) =
            if (s.averageBitrate > 0) s.averageBitrate else s.bitrate
        return candidates.sortedWith(
            compareBy<AudioStream> { trackRank(it) }
                .thenBy { formatRank(it) }
                .thenBy { if (bitrate(it) in 1..192) 0 else 1 }
                .thenByDescending { if (bitrate(it) in 1..192) bitrate(it) else -bitrate(it) }
        ).first()
    }

    /**
     * ストリーム在庫を診断ログへ。URL・トークンは出さず、件数と
     * 形式/解像度/deliveryMethod/コーデック/itagの内訳だけを残す。
     * 次回実機ログで「Extractorが何を返しているか」を特定するため。
     */
    private fun logStreamInventory(info: StreamInfo, isLive: Boolean) {
        DiagLog.log(
            "video",
            "ストリーム在庫 type=${info.streamType} live=$isLive" +
                " 一体型=${info.videoStreams.size} 分離映像=${info.videoOnlyStreams.size}" +
                " 音声=${info.audioStreams.size}" +
                " dash=${if (info.dashMpdUrl.isNullOrBlank()) "無" else "有"}" +
                " hls=${if (info.hlsUrl.isNullOrBlank()) "無" else "有"}"
        )
        logChunked("video", "在庫[一体型] ", summarizeVideoStreams(info.videoStreams))
        logChunked("video", "在庫[分離映像] ", summarizeVideoStreams(info.videoOnlyStreams))
        logChunked("video", "在庫[音声] ", summarizeAudioStreams(info.audioStreams))
    }

    private fun summarizeVideoStreams(streams: List<VideoStream>): String {
        if (streams.isEmpty()) return "なし"
        val groups = streams.groupingBy {
            "${it.format}/${it.deliveryMethod}/${if (it.height > 0) "${it.height}p" else it.resolution}" +
                "/${codecFamily(it.codec)}/itag${it.itag}" +
                "/${if (isDirectUrl(it)) "直接URL" else "直接不可"}"
        }.eachCount()
        return groups.entries.sortedBy { it.key }
            .joinToString(" ") { "${it.key}x${it.value}" }
    }

    private fun summarizeAudioStreams(streams: List<AudioStream>): String {
        if (streams.isEmpty()) return "なし"
        val groups = streams.groupingBy {
            val bitrate = if (it.averageBitrate > 0) it.averageBitrate else it.bitrate
            "${it.format}/${it.deliveryMethod}/${bitrate}kbps/${codecFamily(it.codec)}" +
                "/itag${it.itag}/${it.audioTrackType ?: "種別不明"}" +
                "/${if (isDirectUrl(it)) "直接URL" else "直接不可"}"
        }.eachCount()
        return groups.entries.sortedBy { it.key }
            .joinToString(" ") { "${it.key}x${it.value}" }
    }

    /** DiagLogの1行上限 (300文字) で切れないよう分割して記録する。 */
    private fun logChunked(tag: String, prefix: String, text: String) {
        if (text.length <= 240) {
            DiagLog.log(tag, prefix + text)
            return
        }
        var rest = text
        var part = 1
        while (rest.isNotEmpty()) {
            val chunk = rest.take(220)
            DiagLog.log(tag, "$prefix($part) $chunk")
            rest = rest.drop(220)
            part++
        }
    }

    /** 幅320以上で最小のもの、無ければ最大のもの。 */
    private fun pickThumbnail(candidates: List<Pair<String?, Int>>): String? {
        val valid = candidates.filter { !it.first.isNullOrBlank() }
        if (valid.isEmpty()) return null
        return (valid.filter { it.second >= 320 }.minByOrNull { it.second }
            ?: valid.maxByOrNull { it.second })?.first
    }

    fun describeError(t: Throwable): AppError {
        val kind = t.javaClass.simpleName
        val msg = when (t) {
            is ReCaptchaException, is SignInConfirmNotBotException ->
                "bot判定に引っかかりました。時間を置いて再試行してください"
            is AgeRestrictedContentException -> "年齢制限のある動画です"
            is GeographicRestrictionException -> "この地域では観られない動画です"
            is PrivateContentException -> "非公開の動画です"
            is PaidContentException -> "有料コンテンツです"
            is ContentNotAvailableException -> "この動画は利用できません"
            is HttpResponseException -> "YouTubeがエラーを返しました: ${t.message}"
            is IOException -> "通信に失敗しました。接続を確認してください"
            is ExtractionException -> t.message ?: "動画情報の取得に失敗しました"
            else -> t.message ?: "不明なエラーです"
        }
        val detail = buildString {
            var current: Throwable? = t
            var depth = 0
            while (current != null && depth < 10) {
                if (depth > 0) append("\ncaused by: ")
                append(current.javaClass.name)
                current.message?.let { append(": ").append(it) }
                current = current.cause
                depth++
            }
        }
        return AppError("$msg [$kind]", detail)
    }

    /** Extractorは通信を持たないので、OkHttpでHTTP役を実装して渡す (NewPipe本体と同じ方式)。 */
    private class OkHttpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val body = request.dataToSend()?.toRequestBody()
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(request.httpMethod(), body)
            var hasUserAgent = false
            for ((name, values) in request.headers()) {
                if (name.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                builder.removeHeader(name)
                for (value in values) builder.addHeader(name, value)
            }
            if (!hasUserAgent) {
                builder.header(
                    "User-Agent",
                    USER_AGENT,
                )
            }
            httpClient.newCall(builder.build()).execute().use { response ->
                val responseBody = response.body?.string() ?: ""
                if (response.code == 429) {
                    throw ReCaptchaException("reCAPTCHA Challenge requested", request.url())
                }
                return Response(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    responseBody,
                    response.request.url.toString(),
                )
            }
        }
    }

    private class InMemoryCookieJar : CookieJar {
        private val store = mutableMapOf<String, MutableList<Cookie>>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            for (cookie in cookies) {
                list.removeAll { it.name == cookie.name && it.path == cookie.path }
                list.add(cookie)
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return store[url.host]?.filter { it.expiresAt > now && it.matches(url) }
                ?: emptyList()
        }
    }
}

/** サムネイル取得+メモリキャッシュ。 */
object ThumbLoader {
    private val cache = LruCache<String, Bitmap>(64)
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(url: String?, callback: (Bitmap?) -> Unit) {
        if (url.isNullOrBlank()) {
            callback(null)
            return
        }
        cache.get(url)?.let {
            callback(it)
            return
        }
        executor.execute {
            val bitmap = runCatching {
                val request = okhttp3.Request.Builder().url(url).build()
                YouTubeRepository.httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null
                    else response.body?.byteStream()?.let { BitmapFactory.decodeStream(it) }
                }
            }.getOrNull()
            if (bitmap != null) cache.put(url, bitmap)
            mainHandler.post { callback(bitmap) }
        }
    }
}
