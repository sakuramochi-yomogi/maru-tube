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
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.search.SearchExtractor
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.extractor.stream.StreamExtractor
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

    /** チャンネルID抽出用 (アップロード再生リスト生成、0.9.4)。 */
    private val CHANNEL_ID_REGEX = Regex("UC[0-9A-Za-z_-]{22}")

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

    /**
     * 検索セッション (0.6 追加読み込み用)。extractorと次ページを保持し、
     * searchMore で続きを取得する。新しい検索で置き換わる。
     */
    private class SearchSession(
        val query: String,
        val musicOnly: Boolean,
        val extractor: SearchExtractor,
        var nextPage: Page?,
        var pageCount: Int = 1,
    )

    @Volatile
    private var searchSession: SearchSession? = null

    /**
     * 結果はメインスレッドで返す。error が非nullなら失敗 (短い日本語+例外種別)。
     * hasNext=true なら searchMore で続きが取れる (0.6)。
     * musicOnly=true のときはYouTube Musicの曲検索フィルタ (MUSIC_SONGS) を使う (0.5.2)。
     * 曲として登録されているものだけが並ぶ代わり、Musicに無い動画は出てこない。
     */
    fun search(
        query: String,
        musicOnly: Boolean = false,
        callback: (items: List<VideoItem>, error: AppError?, hasNext: Boolean) -> Unit,
    ) {
        DiagLog.log(
            "search",
            "開始 (キーワード${query.length}文字" + if (musicOnly) ", 音楽のみ=MUSIC_SONGS" else ")"
        )
        executor.execute {
            val result = runCatching { searchBlocking(query, musicOnly) }
            result.fold(
                onSuccess = {
                    DiagLog.log("search", "成功 ${it.first.size}件 次ページ=${if (it.second) "有" else "無"}")
                },
                onFailure = {
                    DiagLog.log("search", "失敗 ${it.javaClass.simpleName}: ${it.message}")
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it.first, null, it.second) },
                    onFailure = { callback(emptyList(), describeError(it), false) },
                )
            }
        }
    }

    /**
     * 検索結果の続きを取得する (0.6)。直前の search と同じ条件のときだけ有効。
     * 条件が違う・次ページが無い場合は空+hasNext=falseを返す。
     */
    fun searchMore(
        query: String,
        musicOnly: Boolean = false,
        callback: (items: List<VideoItem>, error: AppError?, hasNext: Boolean) -> Unit,
    ) {
        val session = searchSession
        if (session == null || session.query != query || session.musicOnly != musicOnly ||
            session.nextPage == null
        ) {
            DiagLog.log(
                "search",
                "追加読み込み不可 (セッション不一致または次ページ無し)"
            )
            mainHandler.post { callback(emptyList(), null, false) }
            return
        }
        DiagLog.log("search", "追加読み込み開始 (${session.pageCount + 1}ページ目)")
        executor.execute {
            val result = runCatching {
                val page = session.nextPage ?: return@runCatching emptyList<VideoItem>() to false
                val resultPage = session.extractor.getPage(page)
                val items = resultPage.items.filterIsInstance<StreamInfoItem>()
                    .map { toVideoItem(it) }
                if (items.isEmpty()) {
                    resultPage.errors.firstOrNull()?.let { throw it }
                }
                session.pageCount++
                session.nextPage = if (resultPage.hasNextPage()) resultPage.nextPage else null
                items to (session.nextPage != null)
            }
            result.fold(
                onSuccess = {
                    DiagLog.log(
                        "search",
                        "追加読み込み成功 +${it.first.size}件 (${session.pageCount}ページ目)" +
                            " 次ページ=${if (it.second) "有" else "無"}"
                    )
                },
                onFailure = {
                    DiagLog.log(
                        "search",
                        "追加読み込み失敗 ${it.javaClass.simpleName}: ${it.message}"
                    )
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it.first, null, it.second) },
                    onFailure = { callback(emptyList(), describeError(it), session.nextPage != null) },
                )
            }
        }
    }

    /** 動画情報キャッシュの保持時間。ストリームURLの期限切れは403復旧の再取得に任せる。 */
    private const val DETAIL_CACHE_TTL_MS = 30 * 60 * 1000L
    private const val DETAIL_CACHE_MAX = 20

    private class CacheEntry(
        val detail: VideoDetail,
        val extractor: StreamExtractor,
        val atMs: Long,
    )

    /** セッション内キャッシュ (URL+画質 -> 情報)。履歴再開や再表示で再取得しないため。 */
    private val detailCache = LinkedHashMap<String, CacheEntry>()

    private fun cacheKey(url: String, quality: Quality) = "$url|${quality.name}"

    @Synchronized
    private fun cachedDetail(url: String, quality: Quality): VideoDetail? {
        val entry = detailCache[cacheKey(url, quality)] ?: return null
        if (System.currentTimeMillis() - entry.atMs > DETAIL_CACHE_TTL_MS) {
            detailCache.remove(cacheKey(url, quality))
            return null
        }
        return entry.detail
    }

    @Synchronized
    private fun putCache(url: String, quality: Quality, detail: VideoDetail, extractor: StreamExtractor) {
        detailCache[cacheKey(url, quality)] =
            CacheEntry(detail, extractor, System.currentTimeMillis())
        while (detailCache.size > DETAIL_CACHE_MAX) {
            detailCache.remove(detailCache.keys.first())
        }
    }

    /** 403復旧などで古いURLを捨てるときに呼ぶ。 */
    @Synchronized
    fun invalidateCache(url: String) {
        detailCache.keys.removeAll { it.startsWith("$url|") }
    }

    fun video(
        url: String,
        quality: Quality = Quality.P720,
        forceRefresh: Boolean = false,
        forceHls: Boolean = false,
        callback: (detail: VideoDetail?, error: AppError?) -> Unit,
    ) {
        if (!forceRefresh && !forceHls) {
            cachedDetail(url, quality)?.let { cached ->
                DiagLog.log("video", "情報キャッシュ命中 画質=${cached.streamLabel}")
                mainHandler.post { callback(cached, null) }
                return
            }
        }
        DiagLog.log(
            "video",
            "情報取得開始 host=${DiagLog.hostOf(url)} 画質設定=${if (forceHls) "HLS強制" else quality.label}" +
                if (forceRefresh) " (再取得)" else ""
        )
        executor.execute {
            val result = runCatching { videoBlocking(url, quality, forceHls) }
            result.fold(
                onSuccess = { (detail, extractor) ->
                    // HLS強制 (復旧はしごの最終段) の結果は通常キャッシュに入れない
                    if (!forceHls) putCache(url, quality, detail, extractor)
                    DiagLog.log(
                        "video",
                        "情報取得成功 ${detail.streamLabel} live=${detail.isLive}"
                    )
                },
                onFailure = {
                    DiagLog.log("video", "情報取得失敗 ${it.javaClass.simpleName}: ${it.message}")
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it.first, null) },
                    onFailure = { callback(null, describeError(it)) },
                )
            }
        }
    }

    /** 関連動画キャッシュ (URL -> 一覧)。画質切替のたびに取り直さないため (0.5.2)。 */
    private val relatedCache = LinkedHashMap<String, List<VideoItem>>()

    /**
     * 関連動画を後から取得する (0.5.1)。再生開始を待たせないため、
     * プレイヤーが再生を始めた後に呼ぶ。取得済みextractorがあれば再利用する。
     *
     * 0.5.2修正: 以前は extractor.relatedStreams を読んでいたが、これは常にnullになる。
     * YoutubeStreamExtractorは getRelatedItems() (MultiInfoItemsCollector) だけを
     * 実装しており、基底クラスの getRelatedStreams() は collectorが
     * StreamInfoItemsCollectorでない場合にnullを返すため。0.5で20件取れていたのは
     * StreamInfo.getInfo が getRelatedItems() 経由で読んでいたから。
     * ここでも getRelatedItems() を読み、StreamInfoItemだけに絞る。
     */
    fun related(url: String, callback: (items: List<VideoItem>) -> Unit) {
        synchronized(this) { relatedCache[url] }?.let { cached ->
            DiagLog.log("video", "関連動画 ${cached.size}件 (キャッシュ)")
            mainHandler.post { callback(cached) }
            return
        }
        executor.execute {
            val startedAt = System.currentTimeMillis()
            var note = "relatedItems経由"
            val items: List<VideoItem> = runCatching {
                init()
                val extractor = synchronized(this) {
                    detailCache.entries.firstOrNull { it.key.startsWith("$url|") }
                        ?.value?.extractor
                } ?: ServiceList.YouTube.getStreamExtractor(url).also {
                    it.fetchPage()
                    note = "relatedItems経由 (extractor新規取得)"
                }
                val collector = extractor.relatedItems
                if (collector == null) {
                    // 年齢制限動画ではextractorがnullを返す
                    note = "relatedItems=null (年齢制限等)"
                    emptyList<VideoItem>()
                } else {
                    collector.getItems().filterIsInstance<StreamInfoItem>()
                        .map { toVideoItem(it) }
                }
            }.getOrElse {
                DiagLog.log("video", "関連動画取得失敗 ${it.javaClass.simpleName}: ${it.message}")
                emptyList()
            }
            if (items.isNotEmpty()) {
                synchronized(this) {
                    relatedCache[url] = items
                    while (relatedCache.size > DETAIL_CACHE_MAX) {
                        relatedCache.remove(relatedCache.keys.first())
                    }
                }
            }
            DiagLog.log(
                "video",
                "関連動画 ${items.size}件 ($note, ${System.currentTimeMillis() - startedAt}ms)"
            )
            mainHandler.post { callback(items) }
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
        uploaderUrl = item.uploaderUrl?.takeIf { it.isNotBlank() },
        uploadedAtMs = runCatching { item.uploadDate?.instant?.toEpochMilli() ?: 0L }
            .getOrDefault(0L),
    )

    // ---- チャンネル (0.7) ----

    /** チャンネル動画一覧セッション (追加読み込み用)。 */
    private class ChannelSession(
        val channelUrl: String,
        val tabHandler: ListLinkHandler?,
        val playlistUrl: String?,
        val route: String,
        var nextPage: Page?,
        var pageCount: Int = 1,
    )

    @Volatile
    private var channelSession: ChannelSession? = null

    /**
     * チャンネルの動画一覧を取得する (0.7、代替経路は0.9.4)。
     * name/avatarは登録情報の更新用。hasNext=trueなら channelVideosMore で続きが取れる。
     */
    fun channelVideos(
        channelUrl: String,
        callback: (
            name: String?, avatarUrl: String?, items: List<VideoItem>,
            error: AppError?, hasNext: Boolean,
        ) -> Unit,
    ) {
        DiagLog.log("channel", "動画一覧取得開始 host=${DiagLog.hostOf(channelUrl)}")
        executor.execute {
            val result = runCatching { channelVideosBlocking(channelUrl) }
            result.fold(
                onSuccess = {
                    DiagLog.log(
                        "channel",
                        "動画一覧取得成功 ${it.third.size}件 経路=${it.route} " +
                            "次ページ=${if (it.fifth) "有" else "無"}"
                    )
                },
                onFailure = {
                    DiagLog.log("channel", "動画一覧取得失敗 ${it.javaClass.simpleName}: ${it.message}")
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it.first, it.second, it.third, null, it.fifth) },
                    onFailure = { callback(null, null, emptyList(), describeError(it), false) },
                )
            }
        }
    }

    /** チャンネル動画一覧の続きを取得する (0.7、代替経路の続きは0.9.4)。 */
    fun channelVideosMore(
        channelUrl: String,
        callback: (items: List<VideoItem>, error: AppError?, hasNext: Boolean) -> Unit,
    ) {
        val session = channelSession
        if (session == null || session.channelUrl != channelUrl || session.nextPage == null) {
            DiagLog.log("channel", "追加読み込み不可 (セッション不一致または次ページ無し)")
            mainHandler.post { callback(emptyList(), null, false) }
            return
        }
        DiagLog.log(
            "channel",
            "追加読み込み開始 (${session.pageCount + 1}ページ目 経路=${session.route})"
        )
        executor.execute {
            val result = runCatching {
                val page = session.nextPage ?: return@runCatching emptyList<VideoItem>() to false
                val resultPage = when {
                    session.playlistUrl != null -> PlaylistInfo.getMoreItems(
                        ServiceList.YouTube, session.playlistUrl, page,
                    )
                    session.tabHandler != null -> ChannelTabInfo.getMoreItems(
                        ServiceList.YouTube, session.tabHandler, page,
                    )
                    else -> return@runCatching emptyList<VideoItem>() to false
                }
                val items = resultPage.items.filterIsInstance<StreamInfoItem>()
                    .map { toVideoItem(it) }
                if (items.isEmpty()) {
                    resultPage.errors.firstOrNull()?.let { throw it }
                }
                session.pageCount++
                session.nextPage = if (resultPage.hasNextPage()) resultPage.nextPage else null
                items to (session.nextPage != null)
            }
            result.fold(
                onSuccess = {
                    DiagLog.log(
                        "channel",
                        "追加読み込み成功 +${it.first.size}件 (${session.pageCount}ページ目) " +
                            "次ページ=${if (it.second) "有" else "無"}"
                    )
                },
                onFailure = {
                    DiagLog.log(
                        "channel",
                        "追加読み込み失敗 ${it.javaClass.simpleName}: ${it.message}"
                    )
                },
            )
            mainHandler.post {
                result.fold(
                    onSuccess = { callback(it.first, null, it.second) },
                    onFailure = { callback(emptyList(), describeError(it), session.nextPage != null) },
                )
            }
        }
    }

    private data class ChannelResult(
        val first: String?,
        val second: String?,
        val third: List<VideoItem>,
        val fourth: Unit = Unit,
        val fifth: Boolean,
        val route: String,
    )

    /** チャンネル動画の1ページ分と、続き取得に必要な経路情報。 */
    private data class ChannelPage(
        val items: List<VideoItem>,
        val nextPage: Page?,
        val tabHandler: ListLinkHandler? = null,
        val playlistUrl: String? = null,
        val route: String,
    )

    private fun channelVideosBlocking(channelUrl: String): ChannelResult {
        init()
        val info = ChannelInfo.getInfo(ServiceList.YouTube, channelUrl)
        val page = fetchChannelPage(info, channelUrl)
        channelSession = ChannelSession(
            channelUrl = channelUrl,
            tabHandler = page.tabHandler,
            playlistUrl = page.playlistUrl,
            route = page.route,
            nextPage = page.nextPage,
        )
        return ChannelResult(
            info.name,
            pickThumbnail(info.avatars.map { it.url to it.width }),
            page.items,
            Unit,
            page.nextPage != null,
            page.route,
        )
    }

    /**
     * チャンネル動画の取得経路 (0.9.4)。
     *
     * 通常チャンネルは従来通り動画タブ (無ければ曲タブ) を最優先する。
     * アーティスト/トピック系など、Extractorがタブ一覧を返さない・動画タブが
     * 無いチャンネルでは、他の動画系タブ、アップロード再生リスト
     * (UU…)、タブURLを直接組み立てた取得、リリース/再生リストタブ内の
     * 再生リスト展開、チャンネル名検索の順に代替経路を試す。
     * どの経路も動画が0件なら失敗として次へ進む。
     */
    private fun fetchChannelPage(info: ChannelInfo, channelUrl: String): ChannelPage {
        val tabs = runCatching { info.tabs }.getOrDefault(emptyList()).orEmpty()
        val tabKinds = tabs.map { tab ->
            runCatching { tab.contentFilters }.getOrNull()
                ?.filter { it.isNotBlank() }
                ?.joinToString("+")
                ?.takeIf { it.isNotBlank() }
                ?: "不明"
        }
        DiagLog.log(
            "channel",
            "タブ一覧=[${if (tabKinds.isEmpty()) "なし" else tabKinds.joinToString(",")}]"
        )

        fun filtersOf(tab: ListLinkHandler): List<String> =
            runCatching { tab.contentFilters }.getOrNull().orEmpty()

        fun tabPage(tab: ListLinkHandler, route: String): ChannelPage {
            val tabInfo = ChannelTabInfo.getInfo(ServiceList.YouTube, tab)
            val items = tabInfo.relatedItems.filterIsInstance<StreamInfoItem>()
                .map { toVideoItem(it) }
            if (items.isEmpty()) {
                tabInfo.errors.firstOrNull()?.let { throw it }
                throw ExtractionException("この経路では動画が見つかりませんでした")
            }
            return ChannelPage(
                items = items,
                nextPage = if (tabInfo.hasNextPage()) tabInfo.nextPage else null,
                tabHandler = tab,
                route = route,
            )
        }

        val attempts = mutableListOf<Pair<String, () -> ChannelPage>>()
        val attemptedFilters = mutableSetOf<String>()

        // 従来経路を最優先し、通常チャンネルの並び・続き取得を変えない。
        for (filter in listOf(ChannelTabs.VIDEOS, ChannelTabs.TRACKS)) {
            tabs.firstOrNull { filter in filtersOf(it) }?.let { tab ->
                attemptedFilters += filter
                attempts += "タブ:$filter" to { tabPage(tab, "タブ:$filter") }
            }
        }
        // 動画系の他タブ。channels/playlists/albumsは動画そのものではないため後段。
        for (filter in listOf(
            ChannelTabs.SHORTS,
            ChannelTabs.LIVESTREAMS,
            ChannelTabs.PODCASTS,
            ChannelTabs.COURSES,
            ChannelTabs.LIKES,
        )) {
            tabs.firstOrNull { filter in filtersOf(it) }?.let { tab ->
                attemptedFilters += filter
                attempts += "タブ:$filter" to { tabPage(tab, "タブ:$filter") }
            }
        }

        // アップロード再生リスト (UC… -> UU…)。タブ一覧が空でも使える。
        uploadsPlaylistUrl(info, channelUrl)?.let { playlistUrl ->
            attempts += "アップロード再生リスト" to {
                val playlist = PlaylistInfo.getInfo(ServiceList.YouTube, playlistUrl)
                val items = playlist.relatedItems.map { toVideoItem(it) }
                if (items.isEmpty()) {
                    playlist.errors.firstOrNull()?.let { throw it }
                    throw ExtractionException("アップロード再生リストが空でした")
                }
                ChannelPage(
                    items = items,
                    nextPage = if (playlist.hasNextPage()) playlist.nextPage else null,
                    playlistUrl = playlistUrl,
                    route = "アップロード再生リスト",
                )
            }
        }

        // タブ一覧に無くても、既知のタブURLを直接組み立てて試す。
        for (filter in listOf(
            ChannelTabs.VIDEOS,
            ChannelTabs.SHORTS,
            ChannelTabs.LIVESTREAMS,
            ChannelTabs.PODCASTS,
            ChannelTabs.COURSES,
        )) {
            if (filter in attemptedFilters) continue
            manualChannelTab(info, channelUrl, filter)?.let { tab ->
                attempts += "直接タブ:$filter" to { tabPage(tab, "直接タブ:$filter") }
            }
        }

        // リリース/再生リストタブは再生リスト一覧なので、先頭数件を展開する。
        for (filter in listOf(ChannelTabs.ALBUMS, ChannelTabs.PLAYLISTS)) {
            val tab = tabs.firstOrNull { filter in filtersOf(it) }
                ?: manualChannelTab(info, channelUrl, filter)
            if (tab != null) {
                val route = "タブ内再生リスト:$filter"
                attempts += route to {
                    val tabInfo = ChannelTabInfo.getInfo(ServiceList.YouTube, tab)
                    val playlists = tabInfo.relatedItems
                        .filterIsInstance<PlaylistInfoItem>()
                        .take(3)
                    if (playlists.isEmpty()) {
                        tabInfo.errors.firstOrNull()?.let { throw it }
                        throw ExtractionException("再生リストが見つかりませんでした")
                    }
                    val items = mutableListOf<VideoItem>()
                    var lastError: Throwable? = null
                    for (playlistItem in playlists) {
                        runCatching {
                            PlaylistInfo.getInfo(ServiceList.YouTube, playlistItem.url)
                                .relatedItems.map { toVideoItem(it) }
                        }.onSuccess { items += it }
                            .onFailure { lastError = it }
                    }
                    val distinct = items.distinctBy { it.url }
                    if (distinct.isEmpty()) {
                        lastError?.let { throw it }
                        throw ExtractionException("再生リスト内の動画が見つかりませんでした")
                    }
                    ChannelPage(items = distinct, nextPage = null, route = route)
                }
            }
        }

        // 最後の代替: チャンネル名で動画検索し、投稿元が一致するものだけ使う。
        attempts += "チャンネル名検索" to {
            channelSearchPage(info, channelUrl)
        }

        var lastError: Throwable? = null
        for ((route, attempt) in attempts) {
            val result = runCatching { attempt() }
            result.onSuccess { page ->
                if (route != "タブ:${ChannelTabs.VIDEOS}" &&
                    route != "タブ:${ChannelTabs.TRACKS}"
                ) {
                    DiagLog.log("channel", "代替経路で取得 経路=$route ${page.items.size}件")
                }
                return page
            }.onFailure { error ->
                lastError = error
                DiagLog.log(
                    "channel",
                    "経路失敗 経路=$route ${error.javaClass.simpleName}: " +
                        (error.message ?: "").take(120)
                )
            }
        }
        throw ExtractionException(
            "このチャンネルの動画一覧を取得できませんでした。時間を置いて再試行してください",
            lastError,
        )
    }

    /** チャンネルID (UC…) からアップロード再生リスト (UU…) のURLを作る。 */
    private fun uploadsPlaylistUrl(info: ChannelInfo, channelUrl: String): String? {
        val channelId = listOf(info.id, info.url, info.originalUrl, channelUrl)
            .firstNotNullOfOrNull { value ->
                value?.let { CHANNEL_ID_REGEX.find(it)?.value }
            }
            ?: return null
        return "https://www.youtube.com/playlist?list=UU${channelId.drop(2)}"
    }

    /** タブ一覧に無い場合に、既知のタブURLからハンドラを組み立てる。 */
    private fun manualChannelTab(
        info: ChannelInfo,
        channelUrl: String,
        filter: String,
    ): ListLinkHandler? {
        val suffix = when (filter) {
            ChannelTabs.VIDEOS -> "/videos"
            ChannelTabs.SHORTS -> "/shorts"
            ChannelTabs.LIVESTREAMS -> "/streams"
            ChannelTabs.ALBUMS -> "/releases"
            ChannelTabs.PLAYLISTS -> "/playlists"
            ChannelTabs.PODCASTS -> "/podcasts"
            ChannelTabs.COURSES -> "/courses"
            else -> return null
        }
        val base = channelBaseUrl(info, channelUrl) ?: return null
        val url = base + suffix
        return ListLinkHandler(url, url, info.id ?: channelUrl, listOf(filter), "")
    }

    private fun channelBaseUrl(info: ChannelInfo, channelUrl: String): String? {
        val raw = listOf(info.url, info.originalUrl, channelUrl)
            .firstOrNull { !it.isNullOrBlank() }
            ?: return null
        var base = raw.substringBefore('?').substringBefore('#').trimEnd('/')
        for (suffix in listOf(
            "/videos", "/shorts", "/streams", "/releases", "/playlists",
            "/podcasts", "/courses", "/featured", "/about",
        )) {
            if (base.endsWith(suffix)) {
                base = base.dropLast(suffix.length)
                break
            }
        }
        // YouTube Music側のURLで登録されていても、通常側のタブURLで試す。
        base = base.replace("://music.youtube.com/", "://www.youtube.com/")
        return base.takeIf { it.contains("youtube.com/") }
    }

    /** チャンネル名検索から、投稿元がこのチャンネルの動画だけを集める。 */
    private fun channelSearchPage(info: ChannelInfo, channelUrl: String): ChannelPage {
        val name = info.name?.takeIf { it.isNotBlank() }
            ?: throw ExtractionException("チャンネル名が分かりませんでした")
        val channelId = listOf(info.id, info.url, info.originalUrl, channelUrl)
            .firstNotNullOfOrNull { value ->
                value?.let { CHANNEL_ID_REGEX.find(it)?.value }
            }
        val extractor = ServiceList.YouTube.getSearchExtractor(
            name,
            listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
            "",
        )
        extractor.fetchPage()
        val searchInfo = SearchInfo.getInfo(extractor)
        val items = searchInfo.relatedItems.filterIsInstance<StreamInfoItem>()
            .filter { item ->
                val uploaderUrl = item.uploaderUrl.orEmpty()
                if (channelId != null) {
                    uploaderUrl.contains(channelId)
                } else {
                    item.uploaderName == name
                }
            }
            .map { toVideoItem(it) }
            .distinctBy { it.url }
        if (items.isEmpty()) {
            searchInfo.errors.firstOrNull()?.let { throw it }
            throw ExtractionException("検索でもこのチャンネルの動画が見つかりませんでした")
        }
        return ChannelPage(items = items, nextPage = null, route = "チャンネル名検索")
    }

    /**
     * 登録チャンネルの新着まとめ (0.7)。各チャンネルの最新数件を並列取得し、
     * 投稿日時の新しい順に並べる。失敗したチャンネルは飛ばす。
     * 取得に時間がかかるため登録数が多い場合は先頭30チャンネルまで。
     */
    fun latestFromChannels(
        channels: List<ChannelSub>,
        callback: (items: List<VideoItem>, error: AppError?, okChannels: Int) -> Unit,
    ) = channelCollection(channels, perChannel = 5, purpose = "新着まとめ", callback = callback)

    /**
     * 登録チャンネル全般の再生用まとめ (0.9.4)。各チャンネル直近20件を
     * 集めて新着順の1キューにする。一部失敗しても取れた分で再生できる。
     */
    fun allChannelVideos(
        channels: List<ChannelSub>,
        callback: (items: List<VideoItem>, error: AppError?, okChannels: Int) -> Unit,
    ) = channelCollection(
        channels,
        perChannel = 20,
        purpose = "登録チャンネル全般",
        callback = callback,
    )

    private fun channelCollection(
        channels: List<ChannelSub>,
        perChannel: Int,
        purpose: String,
        callback: (items: List<VideoItem>, error: AppError?, okChannels: Int) -> Unit,
    ) {
        val targets = channels.take(30)
        DiagLog.log(
            "channel",
            "$purpose 取得開始 登録=${channels.size}件 対象=${targets.size}件 " +
                "各チャンネル最大${perChannel}件"
        )
        executor.execute {
            // 全チャンネル同時取得で通信を詰まらせないよう、集約取得は4並列まで。
            val pool = Executors.newFixedThreadPool(4)
            try {
                val futures = targets.map { channel ->
                    pool.submit<List<VideoItem>> {
                        runCatching {
                            init()
                            val info = ChannelInfo.getInfo(ServiceList.YouTube, channel.url)
                            fetchChannelPage(info, channel.url).items.take(perChannel)
                        }.getOrElse {
                            DiagLog.log(
                                "channel",
                                "$purpose 取得失敗 ${channel.name} ${it.javaClass.simpleName}"
                            )
                            emptyList()
                        }
                    }
                }
                var okChannels = 0
                val merged = mutableListOf<VideoItem>()
                for (future in futures) {
                    val items = runCatching {
                        future.get(90, TimeUnit.SECONDS)
                    }.getOrDefault(emptyList())
                    if (items.isNotEmpty()) okChannels++
                    merged.addAll(items)
                }
                val sorted = merged.distinctBy { it.url }
                    .sortedByDescending { it.uploadedAtMs }
                DiagLog.log(
                    "channel",
                    "$purpose 取得完了 合計${sorted.size}件 " +
                        "(成功${okChannels}/${targets.size}チャンネル)"
                )
                mainHandler.post {
                    if (sorted.isEmpty() && targets.isNotEmpty()) {
                        callback(
                            emptyList(),
                            AppError(
                                "登録チャンネルの動画を取得できませんでした。" +
                                    "時間を置いて再試行してください",
                                "",
                            ),
                            okChannels,
                        )
                    } else {
                        callback(sorted, null, okChannels)
                    }
                }
            } finally {
                pool.shutdown()
            }
        }
    }

    private fun searchBlocking(
        query: String,
        musicOnly: Boolean = false,
    ): Pair<List<VideoItem>, Boolean> {
        init()
        val extractor = ServiceList.YouTube.getSearchExtractor(
            query,
            listOf(
                if (musicOnly) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
                else YoutubeSearchQueryHandlerFactory.VIDEOS
            ),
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
            throw ExtractionException(
                if (musicOnly) "音楽のみ検索で0件でした (YouTube Musicに曲として無い可能性)"
                else "検索結果が0件でした"
            )
        }
        // 追加読み込み用にextractorと次ページを保持する (0.6)
        val nextPage = if (info.hasNextPage()) info.nextPage else null
        searchSession = SearchSession(query, musicOnly, extractor, nextPage)
        return items to (nextPage != null)
    }

    /**
     * 動画情報を取得してストリームを選ぶ。関連動画はここでは取らず、
     * 再生開始後に related() で後から取る (0.5.1: 開始を待たせない)。
     * StreamInfo.getInfo は関連動画や説明文など再生に不要な取得まで
     * 直列に行うため、extractorから必要な項目だけ読む。
     * 選択優先順位は0.4のまま: ライブ=HLS → 一体型 → 分離型 → DASH → HLS。
     */
    private fun videoBlocking(url: String, quality: Quality, forceHls: Boolean = false): Pair<VideoDetail, StreamExtractor> {
        init()
        val extractor = ServiceList.YouTube.getStreamExtractor(url)
        extractor.fetchPage()
        val streamType = runCatching { extractor.streamType }.getOrNull()
        val isLive = streamType == StreamType.LIVE_STREAM ||
            streamType == StreamType.AUDIO_LIVE_STREAM ||
            streamType == StreamType.POST_LIVE_STREAM
        val videoStreams = runCatching { extractor.videoStreams }.getOrDefault(emptyList())
        val videoOnlyStreams =
            runCatching { extractor.videoOnlyStreams }.getOrDefault(emptyList())
        val audioStreams = runCatching { extractor.audioStreams }.getOrDefault(emptyList())
        val dashUrl = runCatching { extractor.dashMpdUrl }.getOrNull()
        val hlsUrl = runCatching { extractor.hlsUrl }.getOrNull()
        // 在庫は要約1行だけ (0.5.1: 診断ログを埋めない)
        DiagLog.log(
            "video",
            "在庫 一体型=${videoStreams.size} 分離映像=${videoOnlyStreams.size}" +
                " 音声=${audioStreams.size} dash=${if (dashUrl.isNullOrBlank()) "無" else "有"}" +
                " hls=${if (hlsUrl.isNullOrBlank()) "無" else "有"} live=$isLive"
        )

        fun makeDetail(
            streamUrl: String,
            audioUrl: String?,
            kind: PlaybackKind,
            label: String,
            width: Int,
            height: Int,
            streamMimeType: String? = null,
            audioMimeType: String? = null,
            streamItag: Int? = null,
            audioItag: Int? = null,
        ): Pair<VideoDetail, StreamExtractor> = VideoDetail(
            url = runCatching { extractor.url }.getOrNull() ?: url,
            title = runCatching { extractor.name }.getOrNull() ?: "(タイトルなし)",
            uploader = runCatching { extractor.uploaderName }.getOrNull() ?: "",
            durationSec = runCatching { extractor.length }.getOrDefault(-1L),
            thumbnailUrl = pickThumbnail(
                runCatching { extractor.thumbnails }.getOrDefault(emptyList())
                    .map { it.url to it.width }
            ),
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
            related = emptyList(),
            uploaderUrl = runCatching { extractor.uploaderUrl }.getOrNull()
                ?.takeIf { it.isNotBlank() },
            uploaderAvatarUrl = pickThumbnail(
                runCatching { extractor.uploaderAvatars }.getOrDefault(emptyList())
                    .map { it.url to it.width }
            ),
        ) to extractor

        if (isLive && !hlsUrl.isNullOrBlank()) {
            DiagLog.log("video", "選択=HLS (ライブ)")
            return makeDetail(hlsUrl, null, PlaybackKind.HLS, "HLS", 0, 0)
        }

        // 403復旧はしごの最終段 (0.6.3): 直接URLが全滅したときの代替として
        // HLSマニフェスト再生を強制する。HLSが無ければ失敗として扱い、
        // はしごを終わらせる (同じ直接URLを選び直しても意味が無いため)。
        if (forceHls) {
            if (!hlsUrl.isNullOrBlank()) {
                DiagLog.log("video", "選択=HLS (復旧はしご最終段・強制)")
                return makeDetail(hlsUrl, null, PlaybackKind.HLS, "HLS", 0, 0)
            }
            throw ExtractionException("HLSフォールバックがありません (hlsUrlなし)")
        }

        // Musicモード: 音声のみ設定なら音声ストリームだけを選ぶ (ライブは上のHLS優先)
        if (quality == Quality.AUDIO) {
            val audioOnly = chooseAudio(audioStreams)
            if (audioOnly != null) {
                DiagLog.log(
                    "video",
                    "選択=音声のみ itag=${audioOnly.itag}" +
                        " client=${safeQueryParam(audioOnly.url, "c") ?: "不明"}" +
                        " ua=${userAgentForStreamUrl(audioOnly.url).second}"
                )
                return makeDetail(
                    audioOnly.url!!, null, PlaybackKind.AUDIO_ONLY, "音声のみ",
                    0, 0, audioOnly.format?.mimeType, null,
                    streamItag = audioOnly.itag,
                )
            }
            DiagLog.log("video", "音声のみ設定だが音声ストリームが無いため通常選択へ")
        }

        chooseMuxed(videoStreams, quality.maxHeight)?.let { chosen ->
            val label = resolutionLabel(chosen) + " 一体型"
            DiagLog.log(
                "video",
                "選択=$label itag=${chosen.itag}" +
                    " client=${safeQueryParam(chosen.url, "c") ?: "不明"}" +
                    " ua=${userAgentForStreamUrl(chosen.url).second}"
            )
            return makeDetail(
                chosen.url!!, null, PlaybackKind.PROGRESSIVE, label,
                chosen.width, chosen.height, chosen.format?.mimeType, null,
                streamItag = chosen.itag,
            )
        }

        val videoOnly = chooseVideoOnly(videoOnlyStreams, quality.maxHeight)
        val audio = chooseAudio(audioStreams)
        if (videoOnly != null && audio != null) {
            val label = resolutionLabel(videoOnly) + " 分離型"
            DiagLog.log(
                "video",
                "選択=$label itag=${videoOnly.itag}+${audio.itag}" +
                    " client=${safeQueryParam(videoOnly.url, "c") ?: "不明"}" +
                    " ua=${userAgentForStreamUrl(videoOnly.url).second}"
            )
            return makeDetail(
                videoOnly.url!!, audio.url!!, PlaybackKind.MERGED, label,
                videoOnly.width, videoOnly.height,
                videoOnly.format?.mimeType, audio.format?.mimeType,
                streamItag = videoOnly.itag, audioItag = audio.itag,
            )
        }

        if (!dashUrl.isNullOrBlank()) {
            DiagLog.log("video", "選択=DASH (一体型/分離型の直接URLなし)")
            return makeDetail(dashUrl, null, PlaybackKind.DASH, "DASH", 0, 0)
        }
        if (!hlsUrl.isNullOrBlank()) {
            DiagLog.log("video", "選択=HLS (最後のフォールバック)")
            return makeDetail(hlsUrl, null, PlaybackKind.HLS, "HLS", 0, 0)
        }

        throw ExtractionException(
            "再生できるストリームがありません" +
                " (一体型${videoStreams.size}件/分離映像${videoOnlyStreams.size}件" +
                "/音声${audioStreams.size}件, 種別=$streamType)"
        )
    }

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
