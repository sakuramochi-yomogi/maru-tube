package jp.maruclaude.marutube

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.view.KeyEvent
import java.lang.ref.WeakReference

/**
 * 外部操作用のMediaSession (0.9、まる連携)。
 *
 * まるチャームの音声コマンド (media.pause等) やイヤホンのメディアボタンが
 * frameworkのMediaController経由で届くようにする。新規依存は足さず
 * android.media.session.MediaSession だけを使う。
 *
 * 置き場所: PlayerActivityのインスタンスではなくプロセス内シングルトン。
 * プレイヤー本体は画面移行 (丸⇔メイン) でActivity間を引き継ぎ、裏再生中は
 * Activityがpauseしたまま生きているため、セッションをActivityに付けると
 * 移行のたびに作り直し・二重作成になる。ここで1つだけ持ち、操作の宛先
 * (owner) だけを現在のPlayerActivityへ付け替える。破棄はプレイヤー画面が
 * 引き継ぎなしで終了したときだけ。
 *
 * リピート/シャッフル: framework APIにはsetRepeatMode相当が無い
 * (AndroidX互換層だけの機能) ため、カスタムアクションで受ける。
 * 契約 (外部アプリ向け):
 * - PlaybackStateのカスタムアクション [ACTION_SET_REPEAT_MODE] を
 *   TransportControls.sendCustomAction(action, extras) で送る。
 *   extras[EXTRA_REPEAT_MODE] = "off" | "all" | "one"
 *   (省略時は OFF→全曲→1曲 の順に切り替え)。
 *   MediaController.sendCommand(同じaction, extras, receiver) でも可。
 * - シャッフルも同様に [ACTION_SET_SHUFFLE_MODE]、
 *   extras[EXTRA_SHUFFLE_MODE] = true | false (省略時は切替)。
 * - 現在のモードは PlaybackState.extras とセッションextrasの
 *   [KEY_REPEAT_MODE] ("off"/"all"/"one") / [KEY_SHUFFLE_MODE] (Boolean)、
 *   カスタムアクションの表示名 (例「リピート: 全曲」) に反映する。
 */
object TubeMediaSession {

    const val ACTION_SET_REPEAT_MODE = "jp.maruclaude.marutube.action.SET_REPEAT_MODE"
    const val ACTION_SET_SHUFFLE_MODE = "jp.maruclaude.marutube.action.SET_SHUFFLE_MODE"
    const val EXTRA_REPEAT_MODE = "repeat_mode"
    const val EXTRA_SHUFFLE_MODE = "shuffle_mode"
    const val KEY_REPEAT_MODE = "jp.maruclaude.marutube.REPEAT_MODE"
    const val KEY_SHUFFLE_MODE = "jp.maruclaude.marutube.SHUFFLE_MODE"
    const val KEY_VERSION = "jp.maruclaude.marutube.VERSION"

    private var session: MediaSession? = null
    private var appContext: Context? = null
    private var ownerRef: WeakReference<PlayerActivity>? = null

    // 直近に外部へ出した再生状態 (位置の外挿と間引き用)
    private var lastState: Int = PlaybackState.STATE_NONE
    private var lastPositionMs: Long = 0L
    private var lastBufferedMs: Long = 0L
    private var lastSpeed: Float = 0f
    private var lastUpdateAtMs: Long = 0L
    private var lastError: String? = null

    // メタデータ再構築用キャッシュ (ジャケット画像の後着・モード反映のため)
    private var metaTitle: String = ""
    private var metaArtist: String = ""
    private var metaDurationMs: Long = -1L
    private var metaMediaId: String = ""
    private var metaArtUrl: String? = null
    private var metaArt: Bitmap? = null

    private val owner: PlayerActivity?
        get() = ownerRef?.get()?.takeIf { !it.isDestroyed }

    /**
     * セッションが無ければ作り、操作の宛先をこの画面へ付ける。
     * PlayerActivity.onCreateから呼ぶ (読み込み中でも外部から見えるように)。
     */
    fun ensure(context: Context, ownerActivity: PlayerActivity) {
        appContext = context.applicationContext
        ownerRef = WeakReference(ownerActivity)
        if (session != null) return
        val created = MediaSession(context.applicationContext, "MaruTube")
        @Suppress("DEPRECATION")
        created.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        created.setCallback(callback, Handler(Looper.getMainLooper()))
        created.setSessionActivity(
            PendingIntent.getActivity(
                context.applicationContext, 3,
                Intent(context.applicationContext, PlayerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        )
        created.isActive = true
        session = created
        DiagLog.log("media", "MediaSession作成 v${Versions.app(context)}")
        publishExtras()
        publishState(force = true)
    }

    /** 通知のMediaStyle等へ渡すトークン。セッションが無ければnull。 */
    fun token(): MediaSession.Token? = session?.sessionToken

    fun isActive(): Boolean = session?.isActive == true

    /**
     * プレイヤー画面が引き継ぎなしで終わったときだけ破棄する。
     * 画面移行で旧画面が終わる場合は owner が新画面へ移っているので、
     * ここでは何もしない (セッションは生き続ける)。
     */
    fun releaseIfOwner(ownerActivity: PlayerActivity) {
        if (ownerRef?.get() !== ownerActivity) return
        ownerRef = null
        session?.let {
            runCatching { it.isActive = false }
            runCatching { it.release() }
            DiagLog.log("media", "MediaSession破棄")
        }
        session = null
        lastState = PlaybackState.STATE_NONE
        lastError = null
    }

    /** 曲名・アーティスト等を外部へ出す。ジャケットは取れたら後から足す。 */
    fun updateMetadata(
        title: String,
        artist: String,
        durationMs: Long,
        mediaId: String,
        artUrl: String?,
    ) {
        metaTitle = title
        metaArtist = artist
        metaDurationMs = durationMs
        metaMediaId = mediaId
        if (artUrl != metaArtUrl) {
            metaArtUrl = artUrl
            metaArt = null
            if (!artUrl.isNullOrBlank()) {
                ThumbLoader.load(artUrl) { bitmap ->
                    if (bitmap != null && metaArtUrl == artUrl) {
                        metaArt = bitmap
                        publishMetadata()
                    }
                }
            }
        }
        publishMetadata()
        publishQueue()
        // 0.9.5: セッションタップで再生中プレイヤーを引き継いで開けるよう、
        // 現在の曲のIntentへ更新する (extras無し起動で空画面になるのを防ぐ)
        val ctx = appContext
        val sess = session
        if (ctx != null && sess != null) {
            val target = PlayerActivity.openNowPlayingIntent(ctx)
                ?: Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                sess.setSessionActivity(
                    PendingIntent.getActivity(
                        ctx, 3, target,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                )
            }
        }
    }

    private fun publishMetadata() {
        val s = session ?: return
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, metaTitle)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, metaTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, metaArtist)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, metaArtist)
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, metaMediaId)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, metaDurationMs)
            .putString(KEY_REPEAT_MODE, repeatModeValue())
            .putLong(KEY_SHUFFLE_MODE, if (shuffleValue()) 1L else 0L)
        metaArtUrl?.takeIf { it.isNotBlank() }?.let {
            builder.putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, it)
            builder.putString(MediaMetadata.METADATA_KEY_ART_URI, it)
        }
        metaArt?.let {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
            builder.putBitmap(MediaMetadata.METADATA_KEY_ART, it)
        }
        runCatching { s.setMetadata(builder.build()) }
            .onFailure { DiagLog.log("media", "メタデータ更新失敗 ${it.javaClass.simpleName}") }
    }

    /** キュー (再生リスト等) を外部へ出す。無ければ空にする。 */
    fun publishQueue() {
        val s = session ?: return
        val items = PlayQueue.items
        if (items.isEmpty()) {
            runCatching {
                s.setQueue(emptyList())
                s.setQueueTitle(null)
            }
            return
        }
        val queue = items.mapIndexed { index, item ->
            val description = MediaDescription.Builder()
                .setMediaId(item.url)
                .setTitle(item.title)
                .setSubtitle(item.uploader)
                .apply {
                    item.thumbnailUrl?.takeIf { it.isNotBlank() }
                        ?.let { setIconUri(Uri.parse(it)) }
                }
                .build()
            MediaSession.QueueItem(description, index.toLong())
        }
        runCatching {
            s.setQueue(queue)
            s.setQueueTitle(PlayQueue.name.ifBlank { "再生キュー" })
        }.onFailure { DiagLog.log("media", "キュー更新失敗 ${it.javaClass.simpleName}") }
    }

    /**
     * 再生状態を外部へ出す。位置は速度から外挿されるので、
     * 同じ状態の連続更新は4秒に1回へ間引く (forceで即時)。
     */
    fun updateState(
        state: Int,
        positionMs: Long,
        bufferedMs: Long,
        speed: Float,
        force: Boolean = false,
        errorMessage: String? = null,
    ) {
        lastState = state
        lastPositionMs = positionMs.coerceAtLeast(0L)
        lastBufferedMs = bufferedMs.coerceAtLeast(0L)
        lastSpeed = speed
        lastError = errorMessage
        publishState(force)
    }

    /** リピート/シャッフルが変わったとき、表示名・extras・メタデータへ反映する。 */
    fun refreshModes(context: Context? = null) {
        if (context != null) appContext = context.applicationContext
        if (session == null) return
        publishExtras()
        publishMetadata()
        publishState(force = true)
    }

    private fun repeatModeValue(): String {
        val context = appContext ?: return "off"
        return when (Store.repeatMode(context)) {
            RepeatMode.OFF -> "off"
            RepeatMode.ALL -> "all"
            RepeatMode.ONE -> "one"
        }
    }

    private fun shuffleValue(): Boolean {
        val context = appContext ?: return false
        return Store.shuffle(context)
    }

    private fun publishExtras() {
        val s = session ?: return
        val extras = Bundle().apply {
            putString(KEY_REPEAT_MODE, repeatModeValue())
            putBoolean(KEY_SHUFFLE_MODE, shuffleValue())
            putString(KEY_VERSION, Versions.app(appContext))
        }
        runCatching { s.setExtras(extras) }
    }

    private fun publishState(force: Boolean) {
        val s = session ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastUpdateAtMs < 4_000L) return
        lastUpdateAtMs = now
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
        val repeatLabel = when (repeatModeValue()) {
            "all" -> "全曲"
            "one" -> "1曲"
            else -> "OFF"
        }
        val builder = PlaybackState.Builder()
            .setActions(actions)
            .setState(lastState, lastPositionMs, lastSpeed, now)
            .setBufferedPosition(lastBufferedMs)
            .addCustomAction(
                PlaybackState.CustomAction.Builder(
                    ACTION_SET_REPEAT_MODE,
                    "リピート: $repeatLabel",
                    android.R.drawable.ic_menu_revert,
                ).build()
            )
            .addCustomAction(
                PlaybackState.CustomAction.Builder(
                    ACTION_SET_SHUFFLE_MODE,
                    "シャッフル: ${if (shuffleValue()) "ON" else "OFF"}",
                    android.R.drawable.ic_menu_sort_by_size,
                ).build()
            )
            .setExtras(
                Bundle().apply {
                    putString(KEY_REPEAT_MODE, repeatModeValue())
                    putBoolean(KEY_SHUFFLE_MODE, shuffleValue())
                }
            )
        if (PlayQueue.index >= 0) {
            builder.setActiveQueueItemId(PlayQueue.index.toLong())
        }
        if (lastState == PlaybackState.STATE_ERROR && !lastError.isNullOrBlank()) {
            builder.setErrorMessage(lastError)
        }
        runCatching { s.setPlaybackState(builder.build()) }
            .onFailure { DiagLog.log("media", "再生状態更新失敗 ${it.javaClass.simpleName}") }
    }

    // ---- 外部からの操作受け口。宛先は現在のPlayerActivity (メインスレッド) ----

    private fun dispatch(name: String, action: (PlayerActivity) -> Unit) {
        val target = owner
        if (target == null) {
            DiagLog.log("media", "外部操作 $name だがプレイヤー画面が無い")
            return
        }
        DiagLog.log("media", "外部操作: $name")
        runCatching { action(target) }
            .onFailure {
                DiagLog.log("media", "外部操作 $name 失敗 ${it.javaClass.simpleName}: ${it.message}")
            }
    }

    private fun handleRepeat(extras: Bundle?) {
        val raw = extras?.getString(EXTRA_REPEAT_MODE)
            ?: extras?.getString(KEY_REPEAT_MODE)
        val mode = when (raw?.lowercase()) {
            "off", "none" -> RepeatMode.OFF
            "all" -> RepeatMode.ALL
            "one", "single" -> RepeatMode.ONE
            else -> {
                // 数値指定 (0=off, 1=one, 2=all) も受ける
                val numeric = when {
                    extras?.containsKey(EXTRA_REPEAT_MODE) == true ->
                        extras.getInt(EXTRA_REPEAT_MODE, -1)
                    extras?.containsKey(KEY_REPEAT_MODE) == true ->
                        extras.getInt(KEY_REPEAT_MODE, -1)
                    else -> -1
                }
                when (numeric) {
                    0 -> RepeatMode.OFF
                    1 -> RepeatMode.ONE
                    2 -> RepeatMode.ALL
                    else -> null // 指定なし = 順に切り替え
                }
            }
        }
        dispatch("リピート${mode?.let { "=${it.label}" } ?: "切替"}") { activity ->
            if (mode != null) activity.mediaSetRepeatMode(mode)
            else activity.mediaCycleRepeatMode()
        }
    }

    private fun handleShuffle(extras: Bundle?) {
        val enabled: Boolean? = when {
            extras?.containsKey(EXTRA_SHUFFLE_MODE) == true ->
                when (val v = extras.get(EXTRA_SHUFFLE_MODE)) {
                    is Boolean -> v
                    is String -> when (v.lowercase()) {
                        "on", "true", "1" -> true
                        "off", "false", "0" -> false
                        else -> null
                    }
                    is Number -> v.toInt() != 0
                    else -> null
                }
            extras?.containsKey(KEY_SHUFFLE_MODE) == true ->
                extras.getBoolean(KEY_SHUFFLE_MODE)
            else -> null
        }
        dispatch("シャッフル${enabled?.let { if (it) "=ON" else "=OFF" } ?: "切替"}") { activity ->
            if (enabled != null) activity.mediaSetShuffle(enabled)
            else activity.mediaToggleShuffle()
        }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = dispatch("再生") { it.mediaPlay() }
        override fun onPause() = dispatch("一時停止") { it.mediaPause() }
        override fun onStop() = dispatch("停止") { it.mediaStop() }
        override fun onSkipToNext() = dispatch("次へ") { it.mediaNext() }
        override fun onSkipToPrevious() = dispatch("前へ") { it.mediaPrevious() }
        override fun onSeekTo(pos: Long) = dispatch("シーク ${pos}ms") { it.mediaSeekTo(pos) }
        override fun onFastForward() = dispatch("10秒送り") { it.mediaSeekBy(10_000L) }
        override fun onRewind() = dispatch("10秒戻し") { it.mediaSeekBy(-10_000L) }
        override fun onSkipToQueueItem(id: Long) =
            dispatch("キュー選択 index=$id") { it.mediaSkipToQueueItem(id.toInt()) }

        override fun onCustomAction(action: String, extras: Bundle?) {
            when (action) {
                ACTION_SET_REPEAT_MODE -> handleRepeat(extras)
                ACTION_SET_SHUFFLE_MODE -> handleShuffle(extras)
                else -> DiagLog.log("media", "未知のカスタムアクション: $action")
            }
        }

        override fun onCommand(
            command: String,
            extras: Bundle?,
            cb: ResultReceiver?,
        ) {
            when (command) {
                ACTION_SET_REPEAT_MODE -> {
                    handleRepeat(extras)
                    cb?.send(0, null)
                }
                ACTION_SET_SHUFFLE_MODE -> {
                    handleShuffle(extras)
                    cb?.send(0, null)
                }
                else -> super.onCommand(command, extras, cb)
            }
        }

        /**
         * イヤホン等のメディアボタン。音量キーはここには来ないし、
         * アプリ内の音量キー割り当て (長押し) にも触らない。
         */
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val event = mediaButtonIntent
                .getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                ?: return false
            if (event.action != KeyEvent.ACTION_DOWN) return true
            val repeatable = event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
            if (event.repeatCount > 0 && !repeatable) return true
            return when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> { onPlay(); true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { onPause(); true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK -> {
                    dispatch("再生/一時停止") { it.mediaTogglePlayPause() }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> { onStop(); true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { onSkipToNext(); true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { onSkipToPrevious(); true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { onFastForward(); true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { onRewind(); true }
                else -> false
            }
        }
    }
}
