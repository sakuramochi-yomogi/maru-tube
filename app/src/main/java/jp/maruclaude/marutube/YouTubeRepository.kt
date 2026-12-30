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
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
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

    fun video(url: String, callback: (detail: VideoDetail?, error: AppError?) -> Unit) {
        DiagLog.log("video", "情報取得開始 host=${DiagLog.hostOf(url)}")
        executor.execute {
            val result = runCatching { videoBlocking(url) }
            result.fold(
                onSuccess = {
                    DiagLog.log(
                        "video",
                        "情報取得成功 画質=${it.streamLabel} ${it.width}x${it.height}" +
                            " live=${it.isLive} streamHost=${DiagLog.hostOf(it.streamUrl)}"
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
        val items = info.relatedItems.filterIsInstance<StreamInfoItem>().map { item ->
            VideoItem(
                url = item.url,
                title = item.name ?: "(タイトルなし)",
                uploader = item.uploaderName ?: "",
                durationSec = item.duration,
                thumbnailUrl = pickThumbnail(item.thumbnails.map { it.url to it.width }),
                isLive = item.streamType == StreamType.LIVE_STREAM ||
                    item.streamType == StreamType.AUDIO_LIVE_STREAM,
                isShort = item.isShortFormContent,
            )
        }
        if (items.isEmpty()) {
            val firstError = info.errors.firstOrNull()
            if (firstError != null) throw firstError
            throw ExtractionException("検索結果が0件でした")
        }
        return items
    }

    private fun videoBlocking(url: String): VideoDetail {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        val isLive = info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM ||
            info.streamType == StreamType.POST_LIVE_STREAM

        // 一体型 (映像+音声) ストリームから選ぶ: MP4優先、360p目安で最大、無ければ最小の上位。
        val progressive = info.videoStreams.filter {
            it.isUrl && !it.url.isNullOrBlank() &&
                it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        val mp4 = progressive.filter { it.format == MediaFormat.MPEG_4 }
        val pool = if (mp4.isNotEmpty()) mp4 else progressive
        val chosen = pool.filter { it.height in 1..360 }.maxByOrNull { it.height }
            ?: pool.minByOrNull { if (it.height > 0) it.height else Int.MAX_VALUE }

        val streamUrl: String
        val label: String
        var width = 0
        var height = 0
        if (chosen != null) {
            streamUrl = chosen.url!!
            width = chosen.width
            height = chosen.height
            val res = chosen.resolution?.takeIf { it.isNotBlank() }
                ?: if (height > 0) "${height}p" else "一体型"
            label = "$res ${chosen.format?.name ?: ""}".trim()
        } else if (!info.hlsUrl.isNullOrBlank()) {
            // ライブ等で一体型が無い場合のフォールバック (MediaPlayerのHLS再生に賭ける)
            streamUrl = info.hlsUrl
            label = "HLS"
        } else {
            throw ExtractionException(
                "再生できる一体型ストリームがありません" +
                    " (一体型${info.videoStreams.size}件/分離映像${info.videoOnlyStreams.size}件" +
                    "/音声${info.audioStreams.size}件, 種別=${info.streamType})"
            )
        }

        return VideoDetail(
            url = info.url ?: url,
            title = info.name ?: "(タイトルなし)",
            uploader = info.uploaderName ?: "",
            durationSec = info.duration,
            thumbnailUrl = pickThumbnail(info.thumbnails.map { it.url to it.width }),
            streamUrl = streamUrl,
            streamLabel = label,
            width = width,
            height = height,
            isLive = isLive,
        )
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
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0",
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
