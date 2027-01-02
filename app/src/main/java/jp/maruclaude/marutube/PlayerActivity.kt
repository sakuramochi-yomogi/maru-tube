package jp.maruclaude.marutube

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.ScaleGestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * プレイヤー: Media3 ExoPlayer + SurfaceView (0.4でMediaPlayerから移行)。
 * 一体型/分離型(映像+音声合体)/DASH/HLSを再生。フィット表示
 * (横幅いっぱい、上下はぼかし背景+タイトル)、縁の進捗アークで表示/シーク。
 * 診断ログ・buffering表示・停滞検知と自動復旧は0.3から継続。0.6.3で403復旧はしご化。
 */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_THUMBNAIL = "thumbnail"
        const val EXTRA_RESUME_MS = "resume_ms"
        /** タップ時刻 (elapsedRealtime)。開始までの所要時間計測用。 */
        const val EXTRA_TAP_MS = "tap_ms"
        /** 既存プレイヤーを引き継いで継続再生する (0.6 画面移行)。 */
        const val EXTRA_CONTINUE = "continue_playback"
        /** まるチャーム連携 (0.8): 音声のみで再生開始する (mode=music)。 */
        const val EXTRA_AUDIO_ONLY = "audio_only"
        /** 一覧タップで開いたら、一時停止/終了状態の引き継ぎでも再生する (0.9)。 */
        const val EXTRA_PLAY_ON_OPEN = "play_on_open"
        /** 開始経路 (診断用、0.9.3)。例: メイン一覧タップ/丸画面タップ/連携autoplay/画面移行。 */
        const val EXTRA_LAUNCH_ROUTE = "launch_route"

        /**
         * 再生セッション (0.6): ExoPlayerインスタンスと再生状態をActivityの外に保持し、
         * メイン画面⇔丸画面の移行時に新しいActivityが引き継ぐ。
         * 作り直しによる再バッファ (音声の途切れ) を避けるため。
         */
        class Session(
            var player: ExoPlayer,
            var owner: PlayerActivity?,
            var listener: Player.Listener?,
            var videoUrl: String,
            var detail: VideoDetail?,
            var quality: Quality,
            var lastVideoQuality: Quality,
            var audioOnlyMode: Boolean,
            var relatedItems: List<VideoItem> = emptyList(),
            var relatedIndex: Int = -1,
            var relatedLoaded: Boolean = false,
            var backStack: List<VideoItem> = emptyList(),
            var recoveryAttempts: Int = 0,
            var recoverySteps: List<RecoveryStep> = emptyList(),
            var recoveryStepIndex: Int = 0,
            var recoveryResumeMs: Long = 0L,
            var prepared: Boolean = false,
            var userPaused: Boolean = false,
            var completed: Boolean = false,
            var lastKnownPositionMs: Long = 0L,
            var transferring: Boolean = false,
        )

        /**
         * 403復旧はしごの1段 (0.6.3)。waitMs待ってから、指定画質
         * (またはHLS強制) で動画情報を取り直して同じ位置から再開する。
         */
        data class RecoveryStep(
            val quality: Quality,
            val forceHls: Boolean,
            val waitMs: Long,
            val label: String,
        )

        private var session: Session? = null

        /**
         * 再生中スナップショット (0.9.5)。メイン画面・丸画面ホーム・通知が
         * ボタンを押さなくても現在の曲と状態を表示し、止められるように、
         * プレイヤー所有画面が状態変化のたびにここへ公開する。
         * 以前は再生状態がPlayerActivityの中だけにあり、丸画面で再生中に
         * メイン画面を開いても再生中表示が無く、止める導線が無かった。
         */
        data class NowPlaying(
            val url: String,
            val title: String,
            val uploader: String,
            val thumbnailUrl: String?,
            val isPlaying: Boolean,
            val playWhenReady: Boolean,
            val userPaused: Boolean,
            val positionMs: Long,
            val durationMs: Long,
            val audioOnly: Boolean,
            val ownerDisplayId: Int,
        ) {
            val stateLabel: String
                get() = when {
                    isPlaying -> "再生中"
                    playWhenReady -> "読み込み中"
                    else -> "一時停止中"
                }
        }

        @Volatile
        var nowPlaying: NowPlaying? = null
            private set

        private val nowPlayingListeners = mutableSetOf<() -> Unit>()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun addNowPlayingListener(listener: () -> Unit) {
            synchronized(nowPlayingListeners) { nowPlayingListeners.add(listener) }
        }

        fun removeNowPlayingListener(listener: () -> Unit) {
            synchronized(nowPlayingListeners) { nowPlayingListeners.remove(listener) }
        }

        private fun publishNowPlaying(snapshot: NowPlaying?) {
            val prev = nowPlaying
            nowPlaying = snapshot
            if (prev?.url != snapshot?.url ||
                prev?.isPlaying != snapshot?.isPlaying ||
                prev?.userPaused != snapshot?.userPaused
            ) {
                DiagLog.log(
                    "sync",
                    "再生状態同期 " + (snapshot?.let {
                        "${it.stateLabel} pos=${it.positionMs}ms ownerDisplay=${it.ownerDisplayId}"
                    } ?: "なし (停止/終了)")
                )
            }
            val listeners = synchronized(nowPlayingListeners) { nowPlayingListeners.toList() }
            if (listeners.isEmpty()) return
            mainHandler.post { listeners.forEach { runCatching { it() } } }
        }

        private fun ownerActivity(): PlayerActivity? =
            session?.owner?.takeIf { !it.isDestroyed }

        /** メイン/丸の再生中バー・通知からの再生/一時停止 (0.9.5)。 */
        fun toggleFromBar(source: String) {
            DiagLog.log("sync", "再生中バー操作: 再生/一時停止 ($source)")
            val owner = ownerActivity()
            if (owner != null) {
                owner.runOnUiThread { owner.mediaTogglePlayPause() }
                return
            }
            val exo = session?.player ?: return
            mainHandler.post {
                if (runCatching { exo.isPlaying || exo.playWhenReady }.getOrDefault(false)) {
                    runCatching { exo.pause() }
                    session?.userPaused = true
                } else {
                    runCatching { exo.play() }
                    session?.userPaused = false
                }
                publishFromSession()
            }
        }

        /** メイン/丸の再生中バー・通知からの停止 (0.9.5)。確実に止める。 */
        fun stopFromBar(source: String) {
            DiagLog.log("sync", "再生中バー操作: 停止 ($source)")
            val owner = ownerActivity()
            if (owner != null) {
                owner.runOnUiThread { owner.mediaStop() }
                return
            }
            // 所有画面が消えていてもセッションのプレイヤーは直接止める
            mainHandler.post {
                runCatching { session?.player?.pause() }
                session?.userPaused = true
                AudioService.stopSelfIfRunning()
                publishNowPlaying(null)
            }
        }

        fun pauseFromBar(source: String) {
            DiagLog.log("sync", "再生中バー操作: 一時停止 ($source)")
            val owner = ownerActivity()
            if (owner != null) {
                owner.runOnUiThread { owner.mediaPause() }
                return
            }
            mainHandler.post {
                runCatching { session?.player?.pause() }
                session?.userPaused = true
                publishFromSession()
            }
        }

        fun nextFromBar(source: String) {
            DiagLog.log("sync", "再生中バー操作: 次へ ($source)")
            val owner = ownerActivity()
            if (owner != null) {
                owner.runOnUiThread { owner.mediaNext() }
            } else {
                DiagLog.log("sync", "次へ: 所有画面が無いため実行できない")
            }
        }

        private fun publishFromSession() {
            val sess = session ?: run { publishNowPlaying(null); return }
            val exo = sess.player
            publishNowPlaying(
                NowPlaying(
                    url = sess.videoUrl,
                    title = sess.detail?.title ?: "",
                    uploader = sess.detail?.uploader ?: "",
                    thumbnailUrl = sess.detail?.thumbnailUrl,
                    isPlaying = runCatching { exo.isPlaying }.getOrDefault(false),
                    playWhenReady = runCatching { exo.playWhenReady }.getOrDefault(false),
                    userPaused = sess.userPaused,
                    positionMs = runCatching { exo.currentPosition }
                        .getOrDefault(sess.lastKnownPositionMs).coerceAtLeast(0L),
                    durationMs = runCatching { exo.duration }.getOrDefault(-1L),
                    audioOnly = sess.audioOnlyMode,
                    ownerDisplayId = sess.owner?.let {
                        runCatching { it.display?.displayId }.getOrNull()
                    } ?: -1,
                )
            )
        }

        /**
         * 明示タップで既存プレイヤーを開く直前の準備 (0.9.7)。
         * CLEAR_TASK起動では旧画面が新画面より先に破棄されるため、
         * 移行中フラグを先に立てないと旧画面のonDestroyがセッションを
         * 解放してしまい、引き継ぎに失敗して一時停止で開いていた。
         * 開く前に再生中 (playWhenReady) だったかを返す。
         * 起動に失敗した場合に備え、所有画面が変わらないままなら
         * 数秒後にフラグを戻す。
         */
        private var lastExplicitOpenAtMs = 0L

        /** 「開く」連打で画面を作り直し続けないための短い間引き (0.9.8)。 */
        fun shouldAcceptOpen(): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (now - lastExplicitOpenAtMs < 900) return false
            lastExplicitOpenAtMs = now
            return true
        }

        /**
         * 既存プレイヤーのタスクを前面へ出す (0.9.8)。
         * 丸画面ホーム (singleInstance) とプレイヤー (singleInstance) が
         * 同じdisplayに並ぶと、CLEAR_TASKで作り直したプレイヤーが
         * ホームの裏に残り、開いても見えないことが実機で起きた
         * (RoundActivityのonPauseが出ず、再生中表示を何度も押していた)。
         * 起動後に自分のタスクを明示的に前面へ寄せる。
         */
        fun bringPlayerTaskToFront(context: android.content.Context) {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
                ?: return
            runCatching {
                am.appTasks.firstOrNull { task ->
                    runCatching {
                        task.taskInfo.baseActivity?.className ==
                            PlayerActivity::class.java.name
                    }.getOrDefault(false)
                }?.moveToFront()
            }
        }

        fun prepareContinueOpen(source: String, url: String? = null): Boolean {
            val sess = session
            if (sess == null || (url != null && sess.videoUrl != url)) {
                DiagLog.log("sync", "開く操作 ($source) セッションなし 引き継ぎ準備=なし")
                return nowPlaying?.playWhenReady == true
            }
            val exo = sess.player
            val wasPlaying = runCatching { exo.playWhenReady }.getOrDefault(false)
            val pos = runCatching { exo.currentPosition }
                .getOrDefault(sess.lastKnownPositionMs).coerceAtLeast(0L)
            sess.lastKnownPositionMs = pos
            sess.transferring = true
            val ownerAtPrepare = sess.owner
            mainHandler.postDelayed({
                if (session === sess && sess.transferring && sess.owner === ownerAtPrepare) {
                    sess.transferring = false
                    DiagLog.log("sync", "開く操作 ($source) 引き継ぎ未完了のため移行中フラグを戻した")
                }
            }, 5_000)
            DiagLog.log(
                "sync",
                "開く操作 ($source) 状態=${if (wasPlaying) "再生中" else "一時停止中"} " +
                    "pos=${pos}ms 引き継ぎ準備=する"
            )
            return wasPlaying
        }

        /**
         * 再生中プレイヤーを指定displayで開くIntent (0.9.5、0.9.7修正)。
         * explicitOpen=true (再生中表示の「開く」タップ) では移行準備を
         * してから開くため、再生中なら再バッファせず再生が続き、
         * 一時停止中なら止まったまま開く。引き継ぎに失敗しても、
         * 開く前に再生中だった場合だけ続き位置から再開する。
         * 通知・MediaSession用のPendingIntentでは作成時点で移行準備を
         * できないため、再生中だった印だけを渡して再開に使う。
         */
        fun openNowPlayingIntent(
            context: android.content.Context,
            explicitOpen: Boolean = false,
            source: String = "通知/セッション",
            targetDisplayId: Int = -1,
        ): Intent? {
            val snap = nowPlaying ?: return null
            val sess = session?.takeIf { it.videoUrl == snap.url }
            val wasPlaying = if (explicitOpen) {
                prepareContinueOpen(source, snap.url)
            } else {
                sess?.let { runCatching { it.player.playWhenReady }.getOrDefault(false) }
                    ?: snap.playWhenReady
            }
            val pos = sess?.let {
                runCatching { it.player.currentPosition }.getOrDefault(it.lastKnownPositionMs)
            }?.coerceAtLeast(0L) ?: snap.positionMs
            // 0.9.8: 通知更新のたびにIntentを作るため、ここでは記録しない
            // (診断が「開くIntent作成」で埋まっていた)。
            return Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, snap.url)
                putExtra(EXTRA_TITLE, snap.title)
                putExtra(EXTRA_THUMBNAIL, snap.thumbnailUrl)
                putExtra(EXTRA_RESUME_MS, pos)
                putExtra(EXTRA_TAP_MS, SystemClock.elapsedRealtime())
                putExtra(EXTRA_CONTINUE, true)
                // 開く前に再生中だった場合だけ再開する印 (0.9.7)。
                // 一時停止中はfalseで、止まったまま開く (0.9.3維持)。
                putExtra(EXTRA_PLAY_ON_OPEN, wasPlaying)
                putExtra(EXTRA_LAUNCH_ROUTE, "画面移行")
                // 0.9.8: 既存プレイヤーが開きたいdisplayに居る場合は
                // 作り直さず、既存タスクを前面へ出す。CLEAR_TASKで
                // 作り直すと丸画面ホームの裏に残って見えなかった。
                // 別displayから移す場合だけ従来通り作り直して引き継ぐ。
                val ownerDisplay = sess?.owner?.let {
                    runCatching { it.display?.displayId }.getOrNull()
                } ?: snap.ownerDisplayId
                if (explicitOpen && sess != null && ownerDisplay == targetDisplayId) {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                } else {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK
                    )
                }
            }
        }

        /** 同じ動画が再生セッションとして生きていて引き継げるか。 */
        fun hasContinuable(url: String): Boolean {
            val s = session ?: return false
            return s.player.playbackState != Player.STATE_IDLE && s.videoUrl == url
        }

        /** 現在生きているプレイヤー (二重生成防止用、弱参照)。 */
        private var activeRef: java.lang.ref.WeakReference<PlayerActivity>? = null
        private var pendingAfterDestroy: (() -> Unit)? = null

        /**
         * 既存プレイヤーが別display等で残っている場合は、先に終了させてから
         * 次を開く (0.5.1)。残したまま丸画面へ開くとタスクを引きずって
         * boundsが崩れたり (552x1188)、二重に情報取得が走ったりしたため。
         */
        fun finishExistingThen(action: () -> Unit) {
            val active = activeRef?.get()
            if (active == null || active.isFinishing || active.isDestroyed) {
                action()
                return
            }
            DiagLog.log(
                "player",
                "既存プレイヤーを終了してから開く ${DiagLog.displayInfo(active)}"
            )
            pendingAfterDestroy = action
            active.finish()
            Handler(Looper.getMainLooper()).postDelayed({
                pendingAfterDestroy?.let {
                    pendingAfterDestroy = null
                    DiagLog.log("player", "既存プレイヤー終了待ちタイムアウト、そのまま開く")
                    runCatching { it() }
                }
            }, 1_200)
        }
    }

    private lateinit var container: FrameLayout
    private lateinit var backgroundThumb: ImageView
    private lateinit var surfaceView: SurfaceView
    private lateinit var overlay: FrameLayout
    private lateinit var titleLabel: TextView
    private lateinit var metaLabel: TextView
    private lateinit var centerIcon: TextView
    private lateinit var timeLabel: TextView
    private lateinit var arcView: ProgressArcView
    private lateinit var loadingView: LinearLayout
    private lateinit var loadingLabel: TextView
    private lateinit var bufferingLabel: TextView
    /** 丸画面用の小さな操作結果ラベル (0.9.6)。Toastは丸画面で巨大化するため使わない。 */
    private var statusLabel: TextView? = null
    private lateinit var errorView: LinearLayout
    private lateinit var errorLabel: TextView
    private var lastErrorReport: String? = null

    private var player: ExoPlayer? = null
    private var detail: VideoDetail? = null
    private var videoUrl: String = ""
    private var prepared = false
    private var wasPlayingBeforePause = false
    private var surfaceReady = false
    private var pendingDetail: VideoDetail? = null
    private var pendingResumeMs = 0L
    private var bufferingPercent = 0
    private var bufferedPositionMs = 0L
    private var playbackState = Player.STATE_IDLE
    private var userPaused = false
    private var completed = false
    /** 読み込み中に外部から一時停止されたら、再生開始時に止めたままにする (0.9)。 */
    private var pauseWhenReady = false
    /**
     * 明示的な再生操作があるまで自動再生しない (0.9.3)。復元・意図しない
     * 起動・一時停止/停止で立て、タップ再生・外部再生コマンド等の
     * 明示操作でのみ下ろす。情報取得・403復旧はしご・停滞復旧を
     * 経由しても playWhenReady=false を維持し、勝手に鳴り出さない。
     */
    private var suppressAutoplay = false
    /** 前面 (onResume済み) か。診断ログで画面OFF/裏の復元を判別する (0.9.3)。 */
    private var foreground = false
    /** 外部から停止された状態 (MediaSessionへSTOPPEDを出し続けるため、0.9)。 */
    private var mediaStopped = false
    /** 自動復旧の試行回数 (手動の再試行・動画切替・復旧成功でリセット)。 */
    private var recoveryAttempts = 0
    /** 403復旧はしご (0.6.3): 段階的な代替試行の列と現在位置。 */
    private var recoverySteps: List<RecoveryStep> = emptyList()
    private var recoveryStepIndex = 0
    /** 復旧開始時の再生位置。ここから10秒進んだら復旧成功とみなす。 */
    private var recoveryResumeMs = 0L
    /** 予約中の復旧実行を無効化するための世代番号。 */
    private var recoveryToken = 0
    private var lastKnownPositionMs = 0L
    private var lastProgressAtMs = 0L
    private var lastBufferedProgressAtMs = 0L
    private var heartbeatCount = 0

    // 0.5: 画質/フィル/関連/キュー/Music
    private var quality: Quality = Quality.P720
    private var fillMode = false
    private var audioOnlyMode = false
    private var initialResumeMs = 0L
    private var relatedItems: List<VideoItem> = emptyList()
    private var relatedIndex = -1
    private var relatedLoaded = false
    /** 画面OFF/裏で音声継続中か (0.5.1)。 */
    private var backgroundPlaying = false
    // 開始までの所要時間計測 (0.5.1)
    private var tapAtMs = 0L
    /** 開始時間計測の起点。初回はタップ時刻、切替・再試行はその操作時刻 (0.5.2)。 */
    private var timingBaseMs = 0L
    /**
     * 情報取得の世代番号 (0.5.2)。画質切替を続けて行うと複数の取得が並走するため、
     * 最新の世代の結果だけを有効にし、古い結果は破棄する。
     */
    private var loadGeneration = 0
    private var loadStartedAtMs = 0L
    private var infoDoneAtMs = 0L
    private var playbackStartedAtMs = 0L
    private var timingLogged = false
    private val backStack = mutableListOf<VideoItem>()
    private lateinit var qualityButton: android.widget.Button
    private var audioToggleButton: android.widget.Button? = null
    private var fullscreenButton: android.widget.Button? = null
    /** 音声のみから動画に戻すときの画質 (0.5.2)。 */
    private var lastVideoQuality: Quality = Quality.P720
    /** メイン画面の全画面モード (横向き没入、0.5.2)。丸画面のフィルとは別物。 */
    private var fullscreenMode = false
    /** メイン全画面用の直線シークバー (0.6)。丸画面ではアークのまま。 */
    private var seekBar: SeekBar? = null
    private var seekDragging = false
    private var transferButton: android.widget.Button? = null
    private var shuffleButton: android.widget.Button? = null
    private var repeatButton: android.widget.Button? = null
    private var backButton: android.widget.Button? = null
    private var addListButton: android.widget.Button? = null
    /** チャンネル登録/解除 (0.7)。 */
    private var subscribeButton: android.widget.Button? = null
    private var charmButton: android.widget.Button? = null
    private var diagLineView: TextView? = null
    /** 下部コントロールバー (0.6.2): 時間/シークバー/ボタンを1か所にまとめる。 */
    private lateinit var bottomControls: LinearLayout
    private lateinit var buttonRowA: LinearLayout
    private lateinit var buttonRowB: LinearLayout
    private var controlsLayoutMode: String = ""
    /** メニュー (コントロール) が表示中か (0.6.1 YouTube式タップ判定用)。 */
    private var overlayVisible = true
    private lateinit var volumeKeys: VolumeLongPress
    private val hideStatusRunnable = Runnable { statusLabel?.visibility = View.GONE }
    private val hideOverlayRunnable = Runnable {
        // 一時停止中・終了時はメニューを出し続ける (0.6.1)
        if (player?.isPlaying == true && !userPaused) setOverlayVisible(false)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val progressTicker = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.currentScreen = "プレイヤー画面"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Ui.prepareWindow(this)
        activeRef = java.lang.ref.WeakReference(this)
        videoUrl = intent?.getStringExtra(EXTRA_URL) ?: ""
        initialResumeMs = intent?.getLongExtra(EXTRA_RESUME_MS, 0L) ?: 0L
        tapAtMs = intent?.getLongExtra(EXTRA_TAP_MS, 0L) ?: 0L
        quality = Store.quality(this)
        // 連携mode=music: この再生だけ音声のみにする (保存済み画質設定は変えない)
        if (intent?.getBooleanExtra(EXTRA_AUDIO_ONLY, false) == true) {
            quality = Quality.AUDIO
            DiagLog.log("link", "音声のみで再生開始 (連携mode=music)")
        }
        lastVideoQuality = if (quality == Quality.AUDIO) Quality.P720 else quality
        fillMode = Store.fillMode(this)
        volumeKeys = VolumeLongPress(
            this,
            onLongUp = { navigateNext("音量上長押し") },
            onLongDown = {
                DiagLog.log("player", "音量下長押しで一覧へ戻る")
                finish()
            },
        )
        AudioService.onStopRequest = {
            runOnUiThread {
                DiagLog.log("music", "停止要求で一時停止")
                runCatching { player?.pause() }
                userPaused = true
                suppressAutoplay = true
                AudioService.stop(this)
                updateMediaState(force = true)
            }
        }
        setContentView(buildLayout())
        Ui.fullscreen(this)
        Ui.forceRoundWindow(this)
        DiagLog.log("player", "onCreate ${DiagLog.displayInfo(this)} host=${DiagLog.hostOf(videoUrl)}")
        logNotificationPermission()

        val initialTitle = intent?.getStringExtra(EXTRA_TITLE)
        if (!initialTitle.isNullOrBlank()) titleLabel.text = initialTitle
        // 外部操作用MediaSession (0.9)。読み込み中から見えるよう先に作る。
        // 画面移行では作り直さず、操作の宛先だけこの画面へ付け替わる。
        TubeMediaSession.ensure(this, this)
        TubeMediaSession.updateMetadata(
            title = initialTitle ?: "",
            artist = "",
            durationMs = -1L,
            mediaId = videoUrl,
            artUrl = intent?.getStringExtra(EXTRA_THUMBNAIL),
        )
        updateMediaState(force = true)
        ThumbLoader.load(intent?.getStringExtra(EXTRA_THUMBNAIL)) { bitmap ->
            if (bitmap != null) backgroundThumb.setImageBitmap(bitmap)
        }
        refreshTransferButton()
        // 開始経路の判定 (0.9.3): 明示操作 (タップ・連携autoplay等) で
        // 開いたときだけ自動再生する。タスク復元・プロセス再生成では
        // 古い起動Intentがそのまま再生されるため、タップ時刻が古い/
        // 無い、または savedInstanceState がある場合は「復元」とみなし、
        // 一時停止状態で開く (突然音楽が鳴る不具合の修正)。
        // 裏再生中に画面を消してつけ直した場合はActivityが再生成されず
        // onResumeだけなので、再生継続の挙動は変わらない。
        val route = intent?.getStringExtra(EXTRA_LAUNCH_ROUTE)?.take(32) ?: "不明"
        val restored = savedInstanceState != null
        val freshExplicit = !restored && isFreshExplicit(intent)
        val playOnOpenExtra = intent?.getBooleanExtra(EXTRA_PLAY_ON_OPEN, false) == true
        // 画面移行 (0.6): 既存プレイヤーを引き継げれば再バッファなしで継続する
        val continuePlayback = intent?.getBooleanExtra(EXTRA_CONTINUE, false) == true
        if (continuePlayback && tryAdoptSession()) {
            // 引き継ぎ成功。情報取得も再生開始もやり直さない。
            // 履歴など一覧タップで開いた場合は、一時停止/終了状態でも再生する
            // (画面移行では再生状態を維持する、0.9)。復元で古いIntentが
            // 再生された場合は、止まっていたものを勝手に鳴らさない (0.9.3)。
            // 0.9.7: 「開く」タップで開く前に再生中だった場合 (playOnOpen)
            // は画面移行でも再生を続ける。一時停止中は印が無く止まったまま。
            val play = freshExplicit && playOnOpenExtra
            // 止まっていたセッションは、復旧経路でも勝手に鳴らさない (0.9.3)。
            // 裏再生中 (playWhenReady=true) の引き継ぎはそのまま継続する。
            if (!play && player?.playWhenReady != true) suppressAutoplay = true
            DiagLog.log(
                "player",
                "開始経路=$route 自動再生=" +
                    (if (play) "する(明示操作)" else "しない(再生状態を維持)") +
                    " ${DiagLog.displayInfo(this)}" +
                    " プロセス起動から=${processAgeMs()}ms"
            )
            if (play) {
                playOnOpen(initialResumeMs)
            }
        } else {
            if (continuePlayback) {
                DiagLog.log("player", "画面移行: 引き継げるセッションが無いため通常開始")
            }
            // 画面移行でセッションを失った場合は、移行前に再生中だった
            // ときだけ再開する (止めたまま移って勝手に鳴らさない、0.9.3)
            val autoplay = freshExplicit && (route != "画面移行" || playOnOpenExtra)
            val resumeMs = if (autoplay) initialResumeMs else restoredResumeMs()
            if (!autoplay) {
                pauseWhenReady = true
                suppressAutoplay = true
                userPaused = true
            }
            DiagLog.log(
                "player",
                "開始経路=${if (freshExplicit) route else "復元/不明($route)"} " +
                    "自動再生=${if (autoplay) "する" else "しない(一時停止で開く)"} " +
                    "resume=${resumeMs}ms ${DiagLog.displayInfo(this)}" +
                    " プロセス起動から=${processAgeMs()}ms"
            )
            loadDetail(resumeMs = resumeMs, fromTap = autoplay)
        }
    }

    /**
     * 明示操作で今開かれたIntentか (0.9.3)。タップ時刻 (elapsedRealtime) が
     * 直近2分以内なら明示操作とみなす。タスク復元では古いIntentが
     * そのまま渡るため時刻が古く、再起動後なら負になる。
     */
    private fun isFreshExplicit(intent: Intent?): Boolean {
        val tapMs = intent?.getLongExtra(EXTRA_TAP_MS, 0L) ?: 0L
        if (tapMs <= 0L) return false
        val ageMs = SystemClock.elapsedRealtime() - tapMs
        return ageMs in 0..120_000L
    }

    /** プロセス起動からの経過。起動直後の復元 (20:01型) の判別用 (0.9.3)。 */
    private fun processAgeMs(): Long =
        SystemClock.elapsedRealtime() - MaruTubeApp.startedAtElapsedMs

    /** 復元で開くときの続き位置。Intentの位置と履歴の位置の新しい方を使う。 */
    private fun restoredResumeMs(): Long {
        val historyPos = Store.history(this)
            .firstOrNull { it.item.url == videoUrl }?.positionMs ?: 0L
        return maxOf(initialResumeMs, historyPos)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newUrl = intent.getStringExtra(EXTRA_URL) ?: return
        DiagLog.log("player", "onNewIntent ${DiagLog.displayInfo(this)} host=${DiagLog.hostOf(newUrl)}")
        if (newUrl == videoUrl && intent.getBooleanExtra(EXTRA_CONTINUE, false)) {
            // システムが既存タスクを移してきた場合。そのまま継続再生する
            session?.transferring = false
            DiagLog.log(
                "player",
                "画面移行: 既存プレイヤーで継続 (onNewIntent) pos=${lastKnownPositionMs}ms ${DiagLog.displayInfo(this)}"
            )
            refreshTransferButton()
            refreshFullscreenButton()
            refreshShuffleRepeatButtons()
            applyOverlayLayout()
            showOverlayTemporarily()
            // 古いIntentの再送では止まっていたものを勝手に鳴らさない (0.9.3)
            val route = intent.getStringExtra(EXTRA_LAUNCH_ROUTE)?.take(32) ?: "不明"
            val play = isFreshExplicit(intent) &&
                intent.getBooleanExtra(EXTRA_PLAY_ON_OPEN, false)
            if (!play && player?.playWhenReady != true) suppressAutoplay = true
            DiagLog.log(
                "player",
                "開始経路=$route(onNewIntent) 自動再生=" +
                    (if (play) "する(明示操作)" else "しない(再生状態を維持)") +
                    " ${DiagLog.displayInfo(this)} プロセス起動から=${processAgeMs()}ms"
            )
            if (play) {
                playOnOpen(intent.getLongExtra(EXTRA_RESUME_MS, 0L))
            }
            return
        }
        if (newUrl != videoUrl) {
            tapAtMs = intent.getLongExtra(EXTRA_TAP_MS, 0L)
            val freshExplicit = isFreshExplicit(intent)
            val route = intent.getStringExtra(EXTRA_LAUNCH_ROUTE)?.take(32) ?: "不明"
            DiagLog.log(
                "player",
                "開始経路=${if (freshExplicit) route else "復元/不明($route)"}(onNewIntent) " +
                    "自動再生=${if (freshExplicit) "する" else "しない(一時停止で開く)"}"
            )
            switchTo(
                VideoItem(
                    newUrl,
                    intent.getStringExtra(EXTRA_TITLE) ?: "",
                    "",
                    -1,
                    intent.getStringExtra(EXTRA_THUMBNAIL),
                ),
                "新しいリンク",
                autoplay = freshExplicit,
            )
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        Ui.forceRoundWindow(this)
        refreshFullscreenButton()
        container.post { applyOverlayLayout() }
        DiagLog.log(
            "player",
            "構成変更 ${DiagLog.displayInfo(this)}" + if (fullscreenMode) " 全画面中" else ""
        )
        detail?.let { d -> container.post { fitSurface(d.width, d.height) } }
    }

    /** 通知許可の状態を記録する。許可要求はメイン画面側で行う (丸画面では出さない)。 */
    private fun logNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            DiagLog.logOnce(
                "notif-permission", "music",
                "通知許可なし (メイン画面の「通知を許可する」から許可すると裏再生の通知と停止ボタンが出る。音声継続自体は有効)"
            )
        }
    }

    private fun buildLayout(): View {
        container = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        // 上下三日月の背景: サムネイルを大きくぼかした代わりに暗く敷く
        backgroundThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.35f
        }
        container.addView(
            backgroundThumb,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )

        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                DiagLog.log("player", "surface生成")
                player?.setVideoSurfaceView(surfaceView)
                pendingDetail?.let { startPlayback(it, pendingResumeMs, "surface生成後") }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                DiagLog.log("player", "surface変更 ${w}x${h}")
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                DiagLog.log("player", "surface破棄 pos=${lastKnownPositionMs}ms")
                // 画面移行中・引き継ぎ済みの旧画面は、新画面の映像面を外さない (0.6)
                val sess = session
                if (sess == null || (sess.owner === this@PlayerActivity && !sess.transferring)) {
                    runCatching { player?.clearVideoSurfaceView(surfaceView) }
                }
            }
        })
        container.addView(
            surfaceView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )

        arcView = ProgressArcView(this)
        container.addView(
            arcView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )

        overlay = FrameLayout(this)
        val margin = (resources.displayMetrics.widthPixels * 0.13f).toInt()

        titleLabel = Ui.label(this, "", 15f, bold = true).apply {
            maxLines = 2
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        overlay.addView(titleLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply { setMargins(margin, margin, margin, 0) })

        metaLabel = Ui.label(this, "", 11.5f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        overlay.addView(metaLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply { setMargins(margin, margin + Ui.dp(this@PlayerActivity, 44f), margin, 0) })

        centerIcon = Ui.label(this, "", 64f).apply {
            gravity = Gravity.CENTER
            setShadowLayer(10f, 0f, 3f, Color.BLACK)
        }
        overlay.addView(centerIcon, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ))

        timeLabel = Ui.label(this, "", 13f).apply {
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }

        bufferingLabel = Ui.label(this, "", 13f, Ui.ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            visibility = View.GONE
        }
        overlay.addView(bufferingLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM,
        ))

        // 操作結果 (シャッフル/リピート等) の小さなラベル (0.9.6)。
        // 丸画面ではシステムToastが画面の大きな割合を占めて読めなかったため、
        // 画面内の小さなピル表示に置き換える。メイン画面は従来通りToast。
        statusLabel = Ui.label(this, "", 12f, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = Ui.roundedBg(Color.argb(210, 28, 28, 36), 16f, this@PlayerActivity)
            setPadding(
                Ui.dp(this@PlayerActivity, 12f), Ui.dp(this@PlayerActivity, 6f),
                Ui.dp(this@PlayerActivity, 12f), Ui.dp(this@PlayerActivity, 6f),
            )
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        overlay.addView(statusLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM,
        ))

        // 小さな診断行 (タップで診断報告コピー)
        diagLineView = Ui.diagLine(this)
        overlay.addView(diagLineView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM,
        ))

        backButton = Ui.button(this, "⌂ 戻る").apply {
            setOnClickListener {
                if (fullscreenMode) setFullscreenMode(false, "戻るボタン") else finish()
            }
        }

        backButton?.contentDescription = "戻る"
        qualityButton = Ui.button(this, "画質: ${quality.label}").apply {
            setOnClickListener { cycleQuality() }
        }

        qualityButton.contentDescription = "画質"
        addListButton = Ui.button(this, "＋リスト").apply {
            setOnClickListener { showAddToPlaylistDialog() }
        }

        addListButton?.contentDescription = "リストに追加"
        // チャンネル登録/解除 (0.7)。ログインなし・端末内保存。
        subscribeButton = Ui.button(this, "🔔 登録").apply {
            setOnClickListener { toggleSubscribe() }
        }
        subscribeButton?.contentDescription = "チャンネル登録"
        refreshSubscribeButton()
        // まるチャーム連携 (0.8): 相手が入っている端末だけ「チャームに戻る」
        if (CharmLink.isInstalled(this)) {
            charmButton = Ui.button(this, "チャームに戻る").apply {
                setOnClickListener { CharmLink.open(this@PlayerActivity) }
            }
            charmButton?.contentDescription = "チャームに戻る"
        }
        // 音声のみ⇔動画の一発切替 (0.5.2)。画質ボタンの循環連打は不要。
        audioToggleButton = Ui.button(this, "").apply {
            setOnClickListener { toggleAudioOnly() }
        }
        audioToggleButton?.contentDescription = "音声のみ切替"
        refreshAudioToggleButton()

        // シャッフル/リピート切替 (0.6.1)。
        shuffleButton = Ui.button(this, "").apply {
            setOnClickListener { toggleShuffle() }
        }
        repeatButton = Ui.button(this, "").apply {
            setOnClickListener { toggleRepeat() }
        }
        shuffleButton?.contentDescription = "シャッフル"
        repeatButton?.contentDescription = "リピート"
        refreshShuffleRepeatButtons()

        // メイン画面の全画面 (横向き没入、0.5.2)。丸画面では出さない。
        fullscreenButton = Ui.button(this, "⛶ 全画面").apply {
            setOnClickListener { setFullscreenMode(!fullscreenMode, "全画面ボタン") }
        }
        overlay.addView(fullscreenButton, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44f),
            Gravity.TOP or Gravity.END,
        ).apply { setMargins(0, margin, margin, 0) })
        refreshFullscreenButton()

        // 画面移行ボタン (0.6): メイン⇔丸画面へ再生を継続したまま移る
        transferButton = Ui.button(this, "").apply {
            setOnClickListener { transferToOtherDisplay("移行ボタン") }
        }
        overlay.addView(transferButton, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44f),
            Gravity.TOP or Gravity.START,
        ).apply { setMargins(margin, margin, 0, 0) })

        // メイン全画面用の直線シークバー (0.6)。全画面中だけ表示し、アークは隠す。
        seekBar = SeekBar(this).apply {
            max = 1000
            visibility = View.GONE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val p = player ?: return
                    if (p.duration > 0) {
                        val targetMs = p.duration * progress / 1000
                        timeLabel.text = "⏩ ${formatDuration(targetMs / 1000)} / " +
                            formatDuration(p.duration / 1000)
                    }
                }

                override fun onStartTrackingTouch(bar: SeekBar?) {
                    seekDragging = true
                    setOverlayVisible(true)
                    handler.removeCallbacks(hideOverlayRunnable)
                }

                override fun onStopTrackingTouch(bar: SeekBar?) {
                    seekDragging = false
                    val p = player ?: return
                    if (!prepared || p.duration <= 0) return
                    val fromMs = p.currentPosition
                    val targetMs = p.duration * (bar?.progress ?: 0) / 1000
                    p.seekTo(targetMs)
                    lastProgressAtMs = SystemClock.elapsedRealtime()
                    DiagLog.log("player", "全画面シーク ${fromMs}ms -> ${targetMs}ms")
                    updateTimeLabel()
                    showOverlayTemporarily()
                }
            })
        }
        // 下部コントロールバー (0.6.2): 時間表示→シークバー→ボタン段の順で
        // 画面下部にまとめる。以前は各ボタンが画面幅基準の余白で散らばり、
        // 横向き全画面ではシークバーが画面中央に来ていた。
        buttonRowA = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttonRowB = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottomControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(timeLabel, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            addView(seekBar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@PlayerActivity, 30f),
            ))
            addView(buttonRowA, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            addView(buttonRowB, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Ui.dp(this@PlayerActivity, 4f) })
        }
        overlay.addView(bottomControls, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ))

        container.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )

        loadingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // 明るいサムネイルの上でも「読み込み中/再接続中」が読めるよう暗く敷く
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            addView(ProgressBar(this@PlayerActivity))
            loadingLabel = Ui.label(this@PlayerActivity, "読み込み中…", 15f).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@PlayerActivity, 10f), 0, 0)
            }
            addView(loadingLabel)
        }
        container.addView(
            loadingView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )

        errorView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            // 動画・読み込み表示の上に確実に見えるよう不透明背景+前面
            setBackgroundColor(Color.argb(235, 20, 10, 10))
            elevation = Ui.dp(this@PlayerActivity, 24f).toFloat()
            setPadding(margin, margin, margin, margin)
            addView(Ui.label(this@PlayerActivity, "再生できませんでした", 17f, bold = true).apply {
                gravity = Gravity.CENTER
            })
            errorLabel = Ui.selectable(Ui.label(this@PlayerActivity, "", 13f, Ui.MUTED)).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@PlayerActivity, 8f), 0, Ui.dp(this@PlayerActivity, 14f))
            }
            addView(errorLabel)
            addView(Ui.button(this@PlayerActivity, "エラーをコピー").apply {
                setOnClickListener {
                    lastErrorReport?.let {
                        Ui.copyToClipboard(this@PlayerActivity, "まるチューブ エラー", it)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = Ui.dp(this@PlayerActivity, 8f) }
            })
            addView(Ui.button(this@PlayerActivity, "もう一度試す", accent = true).apply {
                setOnClickListener {
                    DiagLog.log("player", "エラー画面から手動再試行 resume=${lastKnownPositionMs}ms")
                    resetRecovery("手動再試行")
                    loadDetail(manual = true, resumeMs = lastKnownPositionMs, forceRefresh = true)
                }
            })
            addView(Ui.button(this@PlayerActivity, "戻る").apply {
                setOnClickListener { finish() }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(this@PlayerActivity, 8f) }
            })
        }
        container.addView(
            errorView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )

        applyOverlayLayout()
        installGestures()
        return container
    }

    private fun installGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                handleSingleTap()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                toggleFillMode("長押し")
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float,
            ): Boolean {
                // 上下フリック: 上=次 (関連/キュー)、下=前
                if (kotlin.math.abs(velocityY) > 700 &&
                    kotlin.math.abs(velocityY) > kotlin.math.abs(velocityX) * 1.5
                ) {
                    if (velocityY < 0) navigateNext("上フリック") else navigatePrevious("下フリック")
                    return true
                }
                return false
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = player ?: return true
                if (!prepared) return true
                val deltaMs = if (e.x < container.width / 2f) -10_000L else 10_000L
                val target = (p.currentPosition + deltaMs)
                    .coerceIn(0L, if (p.duration > 0) p.duration else Long.MAX_VALUE)
                p.seekTo(target)
                lastProgressAtMs = SystemClock.elapsedRealtime()
                DiagLog.log("player", "シーク ${deltaMs}ms -> ${target}ms")
                flashIcon(if (deltaMs < 0) "⏪" else "⏩")
                updateProgress()
                return true
            }
        })

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    when {
                        detector.scaleFactor > 1.15f && !fillMode -> toggleFillMode("ピンチアウト")
                        detector.scaleFactor < 0.87f && fillMode -> toggleFillMode("ピンチイン")
                    }
                }
            },
        )
        // アークシーク (0.5.1で誤操作対策): 縁に触れただけでは飛ばない。
        // 縁からドラッグして一定量動いたらシーク候補になり、指を離した時点で
        // 1回だけシークする。ドラッグ中は目標位置のプレビューだけ出す。
        var arcCandidate = false
        var arcEngaged = false
        var arcStartFraction = 0f
        var arcTargetFraction = 0f
        var arcFromMs = 0L
        container.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (scaleDetector.isInProgress) return@setOnTouchListener true
            val cx = container.width / 2f
            val cy = container.height / 2f
            val radius = minOf(container.width, container.height) / 2f
            val dist = hypot(event.x - cx, event.y - cy)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    arcCandidate = dist > radius * 0.80f && prepared && !fullscreenMode
                    arcEngaged = false
                    if (arcCandidate) {
                        arcStartFraction = angleFraction(event.x - cx, event.y - cy)
                        arcTargetFraction = arcStartFraction
                        arcFromMs = player?.currentPosition ?: 0L
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (arcCandidate) {
                        arcTargetFraction = angleFraction(event.x - cx, event.y - cy)
                        var delta = kotlin.math.abs(arcTargetFraction - arcStartFraction)
                        if (delta > 0.5f) delta = 1f - delta
                        // 全周の1.5% (約5秒/5分動画) 以上動いたらシーク候補として確定
                        if (delta > 0.015f) arcEngaged = true
                        if (arcEngaged) previewArcSeek(arcTargetFraction)
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (arcCandidate) {
                        val engaged = arcEngaged
                        arcCandidate = false
                        arcEngaged = false
                        if (engaged) {
                            commitArcSeek(arcTargetFraction, arcFromMs)
                        } else {
                            // 縁への単なるタップ: シークせず通常タップとして扱う
                            handleSingleTap()
                        }
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (arcCandidate) {
                        arcCandidate = false
                        arcEngaged = false
                        updateProgress()
                        return@setOnTouchListener true
                    }
                }
            }
            detector.onTouchEvent(event)
        }
    }

    /** 円の縁の角度 (真上=0、時計回り) を0..1の割合に変換する。 */
    private fun angleFraction(dx: Float, dy: Float): Float {
        var fraction = (atan2(dx.toDouble(), -dy.toDouble()) / (2 * Math.PI)).toFloat()
        if (fraction < 0) fraction += 1f
        return fraction
    }

    /** アークドラッグ中のプレビュー (まだシークしない)。 */
    private fun previewArcSeek(fraction: Float) {
        val p = player ?: return
        if (p.duration <= 0) return
        arcView.fraction = fraction
        val targetMs = (fraction * p.duration).toLong()
        timeLabel.text = "⏩ ${formatDuration(targetMs / 1000)} / " +
            formatDuration(p.duration / 1000)
        setOverlayVisible(true)
    }

    /** 指を離した時点で1回だけシークし、診断ログに残す。 */
    private fun commitArcSeek(fraction: Float, fromMs: Long) {
        val p = player ?: return
        if (!prepared || p.duration <= 0) return
        val targetMs = (fraction * p.duration).toLong()
        p.seekTo(targetMs)
        lastProgressAtMs = SystemClock.elapsedRealtime()
        arcView.fraction = fraction
        DiagLog.log("player", "アークシーク ${fromMs}ms -> ${targetMs}ms")
        updateTimeLabel()
        showOverlayTemporarily()
    }

    private fun loadDetail(
        manual: Boolean = false,
        resumeMs: Long = 0L,
        forceRefresh: Boolean = false,
        fromTap: Boolean = false,
        overrideQuality: Quality? = null,
        forceHls: Boolean = false,
        recoveryLabel: String? = null,
    ) {
        if (manual) resetRecovery("手動操作")
        loadStartedAtMs = SystemClock.elapsedRealtime()
        // 開始時間の起点: 初回だけタップ時刻、画質切替・再試行・次動画は操作時刻から測る
        timingBaseMs = if (fromTap && tapAtMs > 0) tapAtMs else loadStartedAtMs
        timingLogged = false
        val generation = ++loadGeneration
        val requestUrl = videoUrl
        // 復旧はしごでは設定画質を変えず、この取得だけ代替画質/HLSを使う (0.6.3)
        val requestQuality = overrideQuality ?: quality
        loadingLabel.text = recoveryLabel
            ?: if (recoveryAttempts > 0) "再接続中… (${recoveryAttempts}回目)" else "読み込み中…"
        loadingView.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        if (videoUrl.isBlank()) {
            showError("動画URLがありません", "再生開始")
            return
        }
        DiagLog.log(
            "player",
            "動画情報取得開始 manual=$manual resume=${resumeMs}ms 世代=$generation" +
                " 前面=$foreground 自動再生抑制=$suppressAutoplay"
        )
        // 手動再試行・画質切替・403復旧ではキャッシュを使わず取り直す
        YouTubeRepository.video(
            requestUrl, requestQuality,
            forceRefresh = forceRefresh || manual, forceHls = forceHls,
        ) { result, error ->
            if (isFinishing || isDestroyed) return@video
            if (generation != loadGeneration) {
                // 画質切替などを続けて行った場合の古い取得結果。再生を上書きしない。
                DiagLog.log(
                    "player",
                    "古い情報取得結果を破棄 世代=$generation (最新=$loadGeneration) 画質=${requestQuality.label}"
                )
                return@video
            }
            if (error != null || result == null) {
                val summary = error?.summary ?: "動画情報の取得に失敗しました"
                // 復旧はしごの途中なら、エラー表示せず次の段へ進む (0.6.3)
                if (recoverySteps.isNotEmpty() && recoveryStepIndex < recoverySteps.size) {
                    DiagLog.log("player", "復旧中の情報取得失敗 -> 次の段へ: $summary")
                    recoverOrError(
                        summary, "動画情報取得: $videoUrl", error?.detail,
                        forceRefetch = true, resumeOverrideMs = resumeMs,
                    )
                } else {
                    showError(summary, "動画情報取得: $videoUrl", error?.detail)
                }
                return@video
            }
            infoDoneAtMs = SystemClock.elapsedRealtime()
            detail = result
            // 関連動画は再生開始後に後から取る (開始を待たせない)
            relatedItems = emptyList()
            relatedIndex = -1
            relatedLoaded = false
            audioOnlyMode = result.playbackKind == PlaybackKind.AUDIO_ONLY
            applyAudioOnlyUi(result)
            saveHistoryNow(resumeMs)
            titleLabel.text = result.title
            metaLabel.text = "${result.uploader} / ${result.streamLabel}" +
                if (result.isLive) " / LIVE" else ""
            refreshSubscribeButton()
            updateMediaMetadata(result)
            ThumbLoader.load(result.thumbnailUrl) { bitmap: Bitmap? ->
                if (bitmap != null) backgroundThumb.setImageBitmap(bitmap)
            }
            if (surfaceReady || audioOnlyMode) {
                startPlayback(result, resumeMs, "情報取得後")
            } else {
                pendingDetail = result
                pendingResumeMs = resumeMs
                DiagLog.log("player", "surface待ちのため再生保留")
            }
            fetchRelatedAsync()
        }
    }

    /** 関連動画を再生開始の後ろで取得する。フリックは取得完了後に有効になる。 */
    private fun fetchRelatedAsync() {
        val targetUrl = videoUrl
        YouTubeRepository.related(targetUrl) { items ->
            if (isFinishing || isDestroyed || videoUrl != targetUrl) return@related
            relatedItems = items
            relatedIndex = -1
            relatedLoaded = true
            syncSession()
        }
    }

    private fun startPlayback(videoDetail: VideoDetail, resumeMs: Long = 0L, reason: String = "") {
        pendingDetail = null
        pendingResumeMs = 0L
        detail = videoDetail
        releasePlayer()
        prepared = false
        completed = false
        // 復元・一時停止中は、情報取得や復旧を経由しても止めたまま (0.9.3)
        val holdPaused = pauseWhenReady || suppressAutoplay
        userPaused = holdPaused
        bufferingPercent = 0
        bufferedPositionMs = resumeMs
        playbackState = Player.STATE_IDLE
        lastKnownPositionMs = resumeMs
        val now = SystemClock.elapsedRealtime()
        lastProgressAtMs = now
        lastBufferedProgressAtMs = now
        playbackStartedAtMs = SystemClock.elapsedRealtime()
        DiagLog.log(
            "player",
            "再生開始 ($reason) ${videoDetail.streamLabel}" +
                " itag=${videoDetail.streamItag ?: "不明"}" +
                (videoDetail.audioItag?.let { "+$it" } ?: "") +
                " client=${YouTubeRepository.safeQueryParam(videoDetail.streamUrl, "c") ?: "不明"}" +
                " ua=${YouTubeRepository.userAgentForStreamUrl(videoDetail.streamUrl).second}" +
                " resume=${resumeMs}ms 前面=$foreground" +
                " 自動再生=${if (holdPaused) "しない(抑制中)" else "する"}"
        )
        // 画面OFF継続用サービスは、前面にいる今のうちに開始しておく
        // (画面OFF後に開始しようとするとOSに止められることがあるため)。
        // 一時停止で開く場合 (復元・外部一時停止中) はサービスも通知も
        // 出さない。再生を始めたときに改めて開始する (0.9.3)。
        if (!holdPaused && (audioOnlyMode || Store.backgroundAudio(this))) {
            AudioService.start(
                this, videoDetail.title, videoDetail.uploader,
                playing = true,
            )
        }
        // 引き継ぎに失敗した旧セッションのプレイヤーが残っていたら止めてから作る
        // (二重に音が鳴るのを防ぐ、0.6)
        session?.let { sess ->
            if (sess.player !== player) {
                DiagLog.log("player", "旧セッションのプレイヤーを解放してから再生開始")
                runCatching { sess.listener?.let { sess.player.removeListener(it) } }
                runCatching { sess.player.stop() }
                runCatching { sess.player.release() }
                session = null
            }
        }
        try {
            val exoPlayer = buildPlayer()
            player = exoPlayer
            exoPlayer.addListener(playerListener)
            // 画面移行用セッションとして保持する (0.6)
            session = Session(
                player = exoPlayer,
                owner = this,
                listener = playerListener,
                videoUrl = videoUrl,
                detail = videoDetail,
                quality = quality,
                lastVideoQuality = lastVideoQuality,
                audioOnlyMode = audioOnlyMode,
                relatedItems = relatedItems,
                relatedIndex = relatedIndex,
                relatedLoaded = relatedLoaded,
                backStack = backStack.toList(),
                recoveryAttempts = recoveryAttempts,
                recoverySteps = recoverySteps,
                recoveryStepIndex = recoveryStepIndex,
                recoveryResumeMs = recoveryResumeMs,
                prepared = false,
                userPaused = holdPaused,
                completed = false,
                lastKnownPositionMs = resumeMs,
            )
            if (surfaceReady) exoPlayer.setVideoSurfaceView(surfaceView)
            exoPlayer.setMediaSource(buildMediaSource(videoDetail), resumeMs)
            // 読み込み中に外部から一時停止されていたら止めたまま開始する (0.9)。
            // 復元・意図しない起動の抑制中も同じく止めたままにし、抑制は
            // 明示的な再生操作まで下ろさない (0.9.3)。
            exoPlayer.playWhenReady = !holdPaused
            if (holdPaused) {
                userPaused = true
                DiagLog.log(
                    "media",
                    "自動再生抑制中のため止めたまま再生開始 前面=$foreground"
                )
            }
            pauseWhenReady = false
            mediaStopped = false
            exoPlayer.prepare()
            TubeMediaSession.ensure(this, this)
            updateMediaMetadata(videoDetail)
            updateMediaState(force = true)
            handler.removeCallbacks(progressTicker)
            handler.post(progressTicker)
        } catch (e: Throwable) {
            DiagLog.log("player", "再生開始例外 ${e.javaClass.simpleName}: ${safeErrorText(e.message)}")
            recoverOrError(
                "再生開始に失敗: ${e.javaClass.simpleName} ${safeErrorText(e.message)}",
                "再生開始: $videoUrl",
                "${e.javaClass.name}: ${safeErrorText(e.message)}",
            )
        }
    }

    private fun buildPlayer(): ExoPlayer {
        // 丸画面は短時間の視聴が中心だが、0.3のHLS細切れ再生を繰り返さないよう
        // 先読みを厚めにする。最小30秒/最大120秒まで溜め、開始は2.5秒、
        // 再バッファ後は5秒溜まってから再開して「止まる→すぐ再開→止まる」を避ける。
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        return ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            // 音の優先権に従う (0.8 まる連携): 通話などが始まると自動で
            // 一時停止し、終わると自動再開する。電話着信等にも同じく譲る。
            .setAudioAttributes(audioAttributes, true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    /**
     * HTTPデータソース。既定UAはExtractor通信と共通だが、リクエストごとに
     * URLの発行クライアント (c=) に合わせたUAへ差し替える。
     * googlevideoのURLは発行クライアントに紐付くことがあり、UA不一致で
     * 403になる場合があるため (0.4実機の初回403対策)。分離型の映像/音声や
     * HLS/DASHのセグメントで発行クライアントが混ざっても追従できる。
     */
    private fun httpDataSourceFactory(): DataSource.Factory {
        val upstream = DefaultHttpDataSource.Factory()
            .setUserAgent(YouTubeRepository.USER_AGENT)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
        return ResolvingDataSource.Factory(upstream) { spec ->
            val (userAgent, _) = YouTubeRepository.userAgentForStreamUrl(spec.uri.toString())
            val headers = spec.httpRequestHeaders.toMutableMap()
            headers["User-Agent"] = userAgent
            spec.buildUpon().setHttpRequestHeaders(headers).build()
        }
    }

    private fun buildMediaSource(videoDetail: VideoDetail): MediaSource {
        val factory = httpDataSourceFactory()
        fun mediaItem(url: String, mimeType: String?): MediaItem =
            MediaItem.Builder()
                .setUri(url)
                .apply { if (!mimeType.isNullOrBlank()) setMimeType(mimeType) }
                .build()
        return when (videoDetail.playbackKind) {
            PlaybackKind.PROGRESSIVE, PlaybackKind.AUDIO_ONLY ->
                ProgressiveMediaSource.Factory(factory)
                .createMediaSource(mediaItem(videoDetail.streamUrl, videoDetail.streamMimeType))
            PlaybackKind.MERGED -> {
                val videoSource = ProgressiveMediaSource.Factory(factory)
                    .createMediaSource(mediaItem(videoDetail.streamUrl, videoDetail.streamMimeType))
                val audioUrl = videoDetail.audioUrl
                    ?: throw IllegalStateException("分離型ですが音声URLがありません")
                val audioSource = ProgressiveMediaSource.Factory(factory)
                    .createMediaSource(mediaItem(audioUrl, videoDetail.audioMimeType))
                MergingMediaSource(videoSource, audioSource)
            }
            PlaybackKind.DASH -> DashMediaSource.Factory(factory)
                .createMediaSource(mediaItem(videoDetail.streamUrl, "application/dash+xml"))
            PlaybackKind.HLS -> HlsMediaSource.Factory(factory)
                .createMediaSource(mediaItem(videoDetail.streamUrl, "application/x-mpegURL"))
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (session?.owner !== this@PlayerActivity) return
            playbackState = state
            val stateName = when (state) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> state.toString()
            }
            DiagLog.log(
                "player",
                "状態=$stateName pos=${lastKnownPositionMs}ms buffered=${bufferedPositionMs}ms" +
                    " 先読み=${(bufferedPositionMs - lastKnownPositionMs).coerceAtLeast(0L) / 1000}秒" +
                    " buffering=$bufferingPercent%" +
                    if (backgroundPlaying) " 裏再生中" else ""
            )
            when (state) {
                Player.STATE_BUFFERING -> {
                    showBuffering(true)
                    updateBufferingLabel()
                }
                Player.STATE_READY -> {
                    val firstReady = !prepared
                    prepared = true
                    loadingView.visibility = View.GONE
                    if (player?.isPlaying == true) showBuffering(false)
                    lastProgressAtMs = SystemClock.elapsedRealtime()
                    lastBufferedProgressAtMs = lastProgressAtMs
                    if (firstReady) {
                        detail?.let { fitSurface(it.width, it.height) }
                        flashIcon("▶")
                        if (!timingLogged) {
                            timingLogged = true
                            val nowMs = SystemClock.elapsedRealtime()
                            val tapBase = if (timingBaseMs > 0) timingBaseMs else loadStartedAtMs
                            DiagLog.log(
                                "player",
                                "開始時間 操作->情報取得完了=${infoDoneAtMs - tapBase}ms" +
                                    " 情報取得->再生開始=${playbackStartedAtMs - infoDoneAtMs}ms" +
                                    " 再生開始->READY=${nowMs - playbackStartedAtMs}ms" +
                                    " 合計=${nowMs - tapBase}ms"
                            )
                        }
                    }
                    updateProgress()
                }
                Player.STATE_ENDED -> {
                    completed = true
                    showBuffering(false)
                    DiagLog.log("player", "再生完了 pos=${lastKnownPositionMs}ms")
                    saveHistoryNow(lastKnownPositionMs)
                    if (PlayQueue.items.isNotEmpty()) {
                        // シャッフル/リピート込みで次曲を選ぶ (0.6.1)。
                        // 選べなければ navigateNext 内で停止処理をする。
                        navigateNext("連続再生", autoAdvance = true)
                    } else {
                        AudioService.stop(this@PlayerActivity)
                        flashIcon("⏹")
                        showOverlayTemporarily()
                    }
                    updateProgress()
                }
            }
            updateMediaState(force = true)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (session?.owner !== this@PlayerActivity) return
            DiagLog.log("player", "isPlaying=$isPlaying pos=${lastKnownPositionMs}ms")
            if (isPlaying) {
                showBuffering(false)
                lastProgressAtMs = SystemClock.elapsedRealtime()
            }
            updateMediaState(force = true)
        }


        override fun onVideoSizeChanged(videoSize: VideoSize) {
            DiagLog.log(
                "player",
                "動画サイズ ${videoSize.width}x${videoSize.height}" +
                    " ratio=${videoSize.pixelWidthHeightRatio}"
            )
            fitSurface(videoSize.width, videoSize.height)
        }

        override fun onRenderedFirstFrame() {
            DiagLog.log("player", "最初のフレーム描画 pos=${lastKnownPositionMs}ms")
        }

        override fun onPlayerError(error: PlaybackException) {
            if (session?.owner !== this@PlayerActivity) return
            prepared = false
            handler.removeCallbacks(progressTicker)
            val cause = error.cause
            val httpError = findHttpError(error)
            val httpDetail = httpError?.let { describeHttpError(it) }
            DiagLog.log(
                "player",
                "onPlayerError code=${error.errorCode} name=${error.errorCodeName}" +
                    " pos=${lastKnownPositionMs}ms buffered=${bufferedPositionMs}ms" +
                    " buffering=$bufferingPercent%" +
                    " cause=${cause?.javaClass?.simpleName}: ${safeErrorText(cause?.message)}" +
                    (httpDetail?.let { " $it" } ?: "")
            )
            // 403は同じURLを再prepareしても直らないことが実機で確認できているため、
            // 同じストリームの作り直しを省略して即座に動画情報を取り直す。
            val is403 = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
                httpError?.responseCode == 403
            if (is403) {
                DiagLog.log("player", "403のため同じURLの再試行を省略し動画情報を取り直す")
            }
            recoverOrError(
                "プレイヤーエラー (${error.errorCodeName})。${detail?.streamLabel ?: "ストリーム"}を再生できませんでした",
                "再生: $videoUrl",
                "${error.javaClass.name} code=${error.errorCode} ${error.errorCodeName}: " +
                    safeErrorText(error.message) +
                    (cause?.let { " / cause=${it.javaClass.name}: ${safeErrorText(it.message)}" } ?: "") +
                    (httpDetail?.let { " / $it" } ?: ""),
                forceRefetch = is403,
            )
        }
    }

    /** エラー文にストリームURL/トークンが混ざらないようURLを伏せる。 */
    private fun safeErrorText(text: String?): String =
        (text ?: "").replace(Regex("https?://\\S+"), "<URL省略>").take(300)

    /** 例外チェーンからHTTPステータス異常を探す。 */
    private fun findHttpError(
        error: Throwable,
    ): HttpDataSource.InvalidResponseCodeException? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 10) {
            if (current is HttpDataSource.InvalidResponseCodeException) return current
            current = current.cause
            depth++
        }
        return null
    }

    /**
     * HTTPエラーの発生ストリームを診断用に要約する。
     * URL全体やトークンは出さず、ホスト名と安全なクエリ (c/itag/mime/source) だけ。
     * itagが選択済みストリームと一致すれば映像/音声のどちらかも示す。
     */
    private fun describeHttpError(
        httpError: HttpDataSource.InvalidResponseCodeException,
    ): String {
        val uri = httpError.dataSpec.uri
        val url = uri.toString()
        val itag = YouTubeRepository.safeQueryParam(url, "itag")?.toIntOrNull()
        val role = when {
            itag != null && itag == detail?.audioItag -> "音声"
            itag != null && itag == detail?.streamItag ->
                if (detail?.playbackKind == PlaybackKind.MERGED) "映像" else "主ストリーム"
            else -> "不明"
        }
        return "httpError status=${httpError.responseCode} role=$role" +
            " itag=${itag ?: "不明"}" +
            " client=${YouTubeRepository.safeQueryParam(url, "c") ?: "不明"}" +
            " ua=${YouTubeRepository.userAgentForStreamUrl(url).second}" +
            " host=${DiagLog.hostOf(url)}" +
            " mime=${YouTubeRepository.safeQueryParam(url, "mime") ?: "不明"}" +
            " source=${YouTubeRepository.safeQueryParam(url, "source") ?: "不明"}"
    }

    /** 復旧状態を初期化する (手動操作・動画切替・復旧成功時)。予約中の復旧も無効化。 */
    private fun resetRecovery(reason: String) {
        if (recoveryAttempts > 0 || recoverySteps.isNotEmpty()) {
            DiagLog.log("player", "復旧状態リセット ($reason) 試行=${recoveryAttempts}回")
        }
        recoveryAttempts = 0
        recoverySteps = emptyList()
        recoveryStepIndex = 0
        recoveryResumeMs = 0L
        recoveryToken++
    }

    /**
     * 403復旧はしごを組み立てる (0.6.3)。
     * 同じ画質で待って再取得 → 画質を落とす (720→480→360) → 音声のみ → HLS。
     * 設定画質そのものは変えず、この動画の復旧中だけ代替を使う。
     */
    private fun buildRecoveryLadder(base: Quality): List<RecoveryStep> {
        val steps = mutableListOf<RecoveryStep>()
        val videoLadder = listOf(Quality.P720, Quality.P480, Quality.P360)
        if (base == Quality.AUDIO) {
            steps += RecoveryStep(Quality.AUDIO, false, 1_500, "音声のみで再取得")
        } else {
            val start = videoLadder.indexOf(base).coerceAtLeast(0)
            for ((i, q) in videoLadder.drop(start).withIndex()) {
                steps += RecoveryStep(
                    q, false,
                    waitMs = if (i == 0) 1_500 else 1_000,
                    label = if (i == 0) "${q.label}で再取得" else "画質を落として再試行 (${q.label})",
                )
            }
            steps += RecoveryStep(Quality.AUDIO, false, 1_000, "音声のみで再試行")
        }
        steps += RecoveryStep(base, true, 2_000, "HLSで再試行")
        return steps
    }

    /**
     * 停滞・エラー時の自動復旧。
     *
     * 403 (forceRefetch) は復旧はしご (0.6.3): 少し待って同じ画質で再取得し、
     * 駄目なら画質を落とす→音声のみ→HLSと段階的に代替を試す。
     * 2026-12-31実機で403が3回連続し、従来の最大2回では足りなかったため。
     * 403以外の停滞・エラーは、まず同じストリームで作り直し、
     * 駄目なら同じはしごへ入る。全段階失敗時のみエラー表示。
     * 再生位置は保持する。
     */
    private fun recoverOrError(
        summary: String,
        operation: String,
        errorDetail: String? = null,
        forceRefetch: Boolean = false,
        resumeOverrideMs: Long? = null,
    ) {
        if (isFinishing || isDestroyed) return
        val resumeMs = resumeOverrideMs ?: lastKnownPositionMs
        if (recoveryAttempts == 0) recoveryResumeMs = resumeMs
        if (suppressAutoplay) {
            DiagLog.log(
                "player",
                "自動復旧に入るが自動再生抑制中のため止めたままにする 前面=$foreground"
            )
        }

        // 403以外・初回・既存ストリームあり: まず同じストリームで作り直す (従来通り)
        val currentDetail = detail
        if (!forceRefetch && recoveryAttempts == 0 && recoverySteps.isEmpty() &&
            currentDetail != null && surfaceReady
        ) {
            recoveryAttempts++
            DiagLog.log(
                "player",
                "自動復旧 ${recoveryAttempts}回目 方式=同じストリームで作り直し" +
                    " 画質=${currentDetail.streamLabel} resume=${resumeMs}ms 理由=$summary"
            )
            showBuffering(true, "再接続中…")
            loadingLabel.text = "再接続中…"
            loadingView.visibility = View.VISIBLE
            errorView.visibility = View.GONE
            startPlayback(currentDetail, resumeMs, "復旧: 同じストリームで作り直し")
            return
        }

        if (recoverySteps.isEmpty()) {
            recoverySteps = buildRecoveryLadder(quality)
            recoveryStepIndex = 0
            DiagLog.log(
                "player",
                "復旧はしご開始 基準画質=${quality.label} 全${recoverySteps.size}段: " +
                    recoverySteps.joinToString(" -> ") { it.label }
            )
        }
        if (recoveryStepIndex >= recoverySteps.size) {
            DiagLog.log(
                "player",
                "復旧はしご全${recoverySteps.size}段失敗 -> エラー表示 (試行=${recoveryAttempts}回)"
            )
            showError(summary, operation, errorDetail)
            return
        }

        val step = recoverySteps[recoveryStepIndex]
        recoveryStepIndex++
        recoveryAttempts++
        val stepLabel = "再接続中… ${step.label} (${recoveryStepIndex}/${recoverySteps.size})"
        DiagLog.log(
            "player",
            "自動復旧 ${recoveryAttempts}回目 はしご${recoveryStepIndex}/${recoverySteps.size}段" +
                " 方式=${if (step.forceHls) "HLS" else step.quality.label}" +
                " 待機=${step.waitMs}ms resume=${resumeMs}ms 理由=$summary"
        )
        showBuffering(true, stepLabel)
        loadingLabel.text = stepLabel
        loadingView.visibility = View.VISIBLE
        errorView.visibility = View.GONE

        // 少し待ってから取り直す (一時的な制限の可能性を考慮)。待機中に
        // 手動操作・動画切替が入ったら token で無効化する。
        val token = ++recoveryToken
        val targetUrl = videoUrl
        handler.postDelayed({
            if (token != recoveryToken || isFinishing || isDestroyed || videoUrl != targetUrl) {
                DiagLog.log("player", "予約した復旧を破棄 (手動操作/切替が入った)")
                return@postDelayed
            }
            YouTubeRepository.invalidateCache(videoUrl)
            loadDetail(
                manual = false, resumeMs = resumeMs, forceRefresh = true,
                overrideQuality = step.quality, forceHls = step.forceHls,
                recoveryLabel = stepLabel,
            )
        }, step.waitMs)
    }

    private fun bufferingText(): String {
        val aheadSec = ((bufferedPositionMs - lastKnownPositionMs).coerceAtLeast(0L)) / 1000
        return "読み込み中… ${bufferingPercent}% (先読み${aheadSec}秒)"
    }

    private fun showBuffering(show: Boolean, text: String? = null) {
        if (show) {
            // 復旧中の「再接続中… (n/m)」表示はbuffering通知で上書きしない
            val label = text
                ?: bufferingLabel.text.toString().takeIf { it.startsWith("再接続中") }
                ?: bufferingText()
            bufferingLabel.text = label
            bufferingLabel.visibility = View.VISIBLE
            bufferingLabel.bringToFront()
            // bufferingLabelはメニュー内にあるため、メニュー自動非表示中は
            // 見えない。中央の読み込み表示も出して待ちが分かるようにする (0.9)。
            if (::loadingView.isInitialized) {
                loadingLabel.text = label
                loadingView.visibility = View.VISIBLE
                loadingView.bringToFront()
            }
        } else {
            bufferingLabel.visibility = View.GONE
            if (::loadingView.isInitialized && prepared) {
                loadingView.visibility = View.GONE
            }
        }
    }

    private fun updateBufferingLabel() {
        if (bufferingLabel.visibility == View.VISIBLE &&
            !bufferingLabel.text.startsWith("再接続中")
        ) {
            bufferingLabel.text = bufferingText()
        }
        if (::loadingLabel.isInitialized && loadingView.visibility == View.VISIBLE &&
            !loadingLabel.text.startsWith("再接続中")
        ) {
            loadingLabel.text = bufferingText()
        }
    }

    /** フィット表示: 動画の縦横比を保ち、画面 (正方形想定) の中に最大で収める。 */
    private fun fitSurface(videoWidth: Int, videoHeight: Int) {
        val w = container.width
        val h = container.height
        if (w == 0 || h == 0) {
            container.post { fitSurface(videoWidth, videoHeight) }
            return
        }
        val vw = if (videoWidth > 0) videoWidth else detail?.width ?: 16
        val vh = if (videoHeight > 0) videoHeight else detail?.height ?: 9
        if (vw <= 0 || vh <= 0) return
        // フィット=全体が収まる / フィル=上下(左右)を切って画面いっぱい
        val scale = if (fillMode) {
            maxOf(w.toFloat() / vw, h.toFloat() / vh)
        } else {
            minOf(w.toFloat() / vw, h.toFloat() / vh)
        }
        val params = surfaceView.layoutParams as FrameLayout.LayoutParams
        params.width = (vw * scale).toInt()
        params.height = (vh * scale).toInt()
        params.gravity = Gravity.CENTER
        surfaceView.layoutParams = params
    }

    private fun togglePlayPause() {
        val p = player ?: return
        if (!prepared && playbackState != Player.STATE_BUFFERING &&
            playbackState != Player.STATE_ENDED
        ) return
        runCatching {
            if (p.isPlaying || p.playWhenReady) {
                p.pause()
                userPaused = true
                suppressAutoplay = true
                AudioService.stop(this)
                DiagLog.log("player", "一時停止 pos=${p.currentPosition}ms")
                flashIcon("⏸")
            } else {
                if (playbackState == Player.STATE_ENDED) {
                    p.seekTo(0L)
                    completed = false
                }
                p.play()
                userPaused = false
                pauseWhenReady = false
                suppressAutoplay = false
                mediaStopped = false
                if (audioOnlyMode || Store.backgroundAudio(this)) {
                    detail?.let { AudioService.start(this, it.title, it.uploader) }
                }
                lastProgressAtMs = SystemClock.elapsedRealtime()
                DiagLog.log("player", "再生再開 pos=${p.currentPosition}ms")
                flashIcon("▶")
            }
            updateMediaState(force = true)
        }.onFailure {
            DiagLog.log("player", "再生/停止例外 ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun flashIcon(icon: String) {
        centerIcon.text = icon
        centerIcon.alpha = 1f
        centerIcon.animate().cancel()
        centerIcon.animate().alpha(0f).setStartDelay(450).setDuration(400).start()
    }

    private fun updateProgress() {
        // 引き継ぎ済みの旧画面のtickerは動かさない (0.6)
        val sess = session
        if (sess != null && sess.owner !== this) return
        val p = player ?: return
        runCatching {
            val durationMs = p.duration
            val pos = p.currentPosition.coerceAtLeast(0L)
            bufferedPositionMs = p.bufferedPosition.coerceAtLeast(0L)
            val newBufferingPercent = p.bufferedPercentage.coerceIn(0, 100)
            if (newBufferingPercent != bufferingPercent) {
                bufferingPercent = newBufferingPercent
                updateBufferingLabel()
            }
            if (durationMs > 0) {
                arcView.fraction = pos.toFloat() / durationMs
                if (fullscreenMode && !seekDragging) {
                    seekBar?.progress = (pos * 1000 / durationMs).toInt().coerceIn(0, 1000)
                }
            }
            updateTimeLabel()
            val now = SystemClock.elapsedRealtime()
            if (pos > lastKnownPositionMs + 300) {
                lastProgressAtMs = now
            }
            if (bufferedPositionMs > pos + 1_000) {
                lastBufferedProgressAtMs = now
            }
            lastKnownPositionMs = pos
            // 復旧後に10秒以上再生が進んだら復旧成功として状態を戻す (0.6.3)。
            // これが無いと、後で起きた別の停滞まで過去の試行回数を引きずる。
            if (recoveryAttempts > 0 && p.isPlaying && pos > recoveryResumeMs + 10_000) {
                DiagLog.log(
                    "player",
                    "復旧成功 (pos=${pos}ms、開始位置=${recoveryResumeMs}msから10秒進行)"
                )
                resetRecovery("復旧成功")
                syncSession()
            }
            // 外部表示の位置更新 (内部で4秒に1回へ間引く、0.9)
            updateMediaState()
            // 10秒ごとのハートビート (位置/長さ/先読み/状態) を診断ログへ
            heartbeatCount++
            if (heartbeatCount % 20 == 0) {
                saveHistoryNow(pos)
                DiagLog.log(
                    "player",
                    "再生中 pos=${pos}ms duration=" +
                        (if (durationMs > 0) "${durationMs}ms" else "不明") +
                        " buffered=${bufferedPositionMs}ms" +
                        " 先読み=${(bufferedPositionMs - pos).coerceAtLeast(0L) / 1000}秒" +
                        " buffering=$bufferingPercent%" +
                        " state=$playbackState playing=${p.isPlaying} playWhenReady=${p.playWhenReady}" +
                        if (backgroundPlaying) " 裏再生中" else ""
                )
            }
            // 停滞検知: 再生したい状態なのに位置も先読みも10秒進まなければ自動復旧。
            // 先読みが育っている間は待つ (ExoPlayerのバッファ回復を邪魔しない)。
            val nearEnd = durationMs > 0 && pos >= durationMs - 2_000
            if (p.playWhenReady && !userPaused && !completed && !nearEnd &&
                playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED &&
                now - lastProgressAtMs > 10_000 &&
                now - lastBufferedProgressAtMs > 10_000
            ) {
                DiagLog.log(
                    "player",
                    "停滞検知 pos=${pos}ms buffered=${bufferedPositionMs}ms" +
                        " buffering=$bufferingPercent% state=$playbackState" +
                        " (10秒進んでいない)"
                )
                lastProgressAtMs = now
                lastBufferedProgressAtMs = now
                recoverOrError(
                    "再生が止まったため再接続を試みました",
                    "停滞検知: $videoUrl",
                )
            }
        }.onFailure {
            DiagLog.log("player", "進捗取得例外 ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun updateTimeLabel() {
        val p = player ?: return
        if (!prepared) {
            timeLabel.text = ""
            return
        }
        val current = formatDuration((p.currentPosition / 1000).toLong())
        val total = if (p.duration > 0) formatDuration((p.duration / 1000).toLong()) else "--:--"
        val remaining = if (p.duration > 0) {
            " (残り -" + formatDuration(((p.duration - p.currentPosition) / 1000).coerceAtLeast(0)) + ")"
        } else ""
        timeLabel.text = "$current / $total$remaining"
    }

    private fun showError(text: String, operation: String = "再生", detail: String? = null) {
        DiagLog.log("player", "エラー表示: $text")
        AudioService.stop(this)
        TubeMediaSession.updateState(
            PlaybackState.STATE_ERROR, lastKnownPositionMs, bufferedPositionMs,
            0f, force = true, errorMessage = text,
        )
        loadingView.visibility = View.GONE
        showBuffering(false)
        errorLabel.text = text
        lastErrorReport = Ui.errorReport(this, operation, text, detail)
        errorView.visibility = View.VISIBLE
        errorView.bringToFront()
    }


    // ---- 0.5: 表示切替・画質・ナビゲーション・Music ----

    private fun setOverlayVisible(visible: Boolean) {
        overlayVisible = visible
        overlay.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** 操作時にメニューを表示し、再生中は4秒で自動的に隠す。一時停止中は出し続ける。 */
    private fun showOverlayTemporarily() {
        setOverlayVisible(true)
        handler.removeCallbacks(hideOverlayRunnable)
        if (player?.isPlaying == true && !userPaused) {
            handler.postDelayed(hideOverlayRunnable, 4_000)
        }
    }

    /**
     * YouTube式タップ (0.6.1): メニュー非表示中のタップはメニュー表示のみで
     * 止めない。メニュー表示中のタップで一時停止/再生を切り替える。
     */
    private fun handleSingleTap() {
        if (!overlayVisible) {
            DiagLog.log("player", "タップ: メニュー表示のみ (再生継続)")
            showOverlayTemporarily()
            return
        }
        togglePlayPause()
        // 一時停止したらメニューは出し続け、再生したら自動で隠す
        showOverlayTemporarily()
    }

    /**
     * プレイヤーメニューの配置 (0.6.2)。
     *
     * 以前は各ボタンに画面幅の13%を余白として付けていたため、横向き
     * 全画面では余白が巨大化し、シークバーが画面中央、ボタンが全体に
     * 散らばっていた。下部は1つのコントロールバー (時間表示→シークバー→
     * ボタン段) として画面下部にまとめ、余白はdp固定にする。
     *
     * - メイン全画面 (横向き): ボタン6個を1段に並べ、シークバーはその
     *   すぐ上。タイトルは左右の上部ボタンと被らない余白を取る。
     * - メイン通常 (縦): ボタン2段、シークバーは段のすぐ上。
     * - 丸画面: 上部は現状維持。下部は小さなチップ2段を円の下部
     *   (フィット表示の動画下端より下) に収め、動画への被りを最小化。
     *
     * 画面移行・回転でdisplayや向きが変わっても寄せ直せるよう、
     * onCreate/onResume/構成変更/全画面切替のたびに呼ぶ。
     */
    private fun applyOverlayLayout() {
        if (!::container.isInitialized || !::bottomControls.isInitialized) return
        val round = isRoundDisplay()
        val fullscreen = !round && fullscreenMode
        val mode = when {
            round -> "round"
            fullscreen -> "fullscreen"
            else -> "main"
        }

        // ボタン段の組み替え (モードが変わったときだけ付け替える)
        if (mode != controlsLayoutMode) {
            controlsLayoutMode = mode
            val rows: List<Pair<LinearLayout, List<android.widget.Button?>>> = if (fullscreen) {
                listOf(
                    buttonRowA to listOf(
                        backButton, audioToggleButton, shuffleButton,
                        repeatButton, qualityButton, addListButton, subscribeButton,
                        charmButton,
                    ),
                    buttonRowB to emptyList(),
                )
            } else {
                listOf(
                    buttonRowA to listOf(
                        audioToggleButton, shuffleButton, repeatButton, subscribeButton,
                    ),
                    buttonRowB to listOf(qualityButton, backButton, addListButton, charmButton),
                )
            }
            for ((row, buttons) in rows) {
                row.removeAllViews()
                row.visibility = if (buttons.isEmpty()) View.GONE else View.VISIBLE
                for (button in buttons) {
                    button ?: continue
                    (button.parent as? ViewGroup)?.removeView(button)
                    row.addView(button, LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
                    ).apply {
                        marginStart = Ui.dp(this@PlayerActivity, 3f)
                        marginEnd = Ui.dp(this@PlayerActivity, 3f)
                    })
                }
            }
        }

        // ボタンの大きさ・文字 (丸画面は小さいチップ)
        val buttonHeight = Ui.dp(this, if (round) 36f else 44f)
        val buttonTextSize = if (round) 12f else 13.5f
        val alpha = if (round) 0.92f else 1f
        listOf(
            qualityButton, backButton, addListButton,
            audioToggleButton, shuffleButton, repeatButton, subscribeButton, charmButton,
        ).forEach { button ->
            button ?: return@forEach
            button.alpha = alpha
            button.minHeight = 0
            button.textSize = buttonTextSize
            button.setPadding(
                Ui.dp(this, if (round) 4f else 10f), 0,
                Ui.dp(this, if (round) 4f else 10f), 0,
            )
            (button.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                params.height = buttonHeight
                button.layoutParams = params
            }
        }
        backButton?.text = if (round) "⌂" else "⌂ 戻る"
        charmButton?.text = if (round) "チャーム" else "チャームに戻る"
        addListButton?.text = if (round) "＋" else "＋リスト"
        refreshQualityButton()
        refreshAudioToggleButton()
        refreshShuffleRepeatButtons()
        refreshSubscribeButton()

        // シークバーはメイン画面 (縦・全画面とも) で下部バー内、
        // アークは丸画面だけ。
        seekBar?.visibility = if (round) View.GONE else View.VISIBLE
        arcView.visibility = if (round) View.VISIBLE else View.GONE
        timeLabel.gravity = if (round) Gravity.CENTER else Gravity.START
        timeLabel.textSize = if (round) 11.5f else 13f
        timeLabel.setPadding(Ui.dp(this, if (round) 0f else 6f), 0, 0, 0)

        // 下部バーの位置と幅
        val barParams = bottomControls.layoutParams as FrameLayout.LayoutParams
        if (round) {
            // 内接正方形 (約329px) に収まる幅で、円の下部に置く
            barParams.width = 336
            barParams.setMargins(0, 0, 0, 24)
            bottomControls.background = null
            bottomControls.setPadding(0, 0, 0, 0)
        } else {
            barParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            val side = Ui.dp(this, if (fullscreen) 18f else 10f)
            barParams.setMargins(side, 0, side, Ui.dp(this, 20f))
            bottomControls.background = Ui.roundedBg(
                Color.argb(150, 12, 12, 18), 18f, this,
            )
            bottomControls.setPadding(
                Ui.dp(this, 8f), Ui.dp(this, 6f),
                Ui.dp(this, 8f), Ui.dp(this, 8f),
            )
        }
        bottomControls.layoutParams = barParams

        // 読み込み表示は下部バーのすぐ上、診断行は最下部
        fun setBottom(view: View?, left: Int, right: Int, bottom: Int) {
            val params = view?.layoutParams as? FrameLayout.LayoutParams ?: return
            params.setMargins(left, 0, right, bottom)
            view.layoutParams = params
        }
        val bufferingBottom = when {
            round -> 112
            fullscreen -> Ui.dp(this, 124f)
            else -> Ui.dp(this, 176f)
        }
        setBottom(bufferingLabel, Ui.dp(this, 16f), Ui.dp(this, 16f), bufferingBottom)
        setBottom(diagLineView, Ui.dp(this, 8f), Ui.dp(this, 8f), Ui.dp(this, 3f))
        // 操作結果ラベルは下部コントロールのすぐ上、円の内側に収める (0.9.6)
        statusLabel?.let { label ->
            label.textSize = if (round) 12f else 13f
            val params = label.layoutParams as? FrameLayout.LayoutParams
            if (params != null) {
                params.width = if (round) 300 else ViewGroup.LayoutParams.WRAP_CONTENT
                params.setMargins(
                    Ui.dp(this, 16f), 0, Ui.dp(this, 16f),
                    if (round) 118 else Ui.dp(this, 190f),
                )
                label.layoutParams = params
            }
        }

        // 上部: タイトル/メタ/移行・全画面ボタン
        val titleParams = titleLabel.layoutParams as FrameLayout.LayoutParams
        val metaParams = metaLabel.layoutParams as FrameLayout.LayoutParams
        val transferParams = transferButton?.layoutParams as? FrameLayout.LayoutParams
        val fullscreenParams = fullscreenButton?.layoutParams as? FrameLayout.LayoutParams
        when {
            round -> {
                // 丸画面の上部は現状維持 (ユーザー指示)
                val margin = (466 * 0.13f).toInt()
                titleLabel.maxLines = 2
                titleParams.setMargins(margin, margin, margin, 0)
                metaParams.setMargins(margin, margin + Ui.dp(this, 44f), margin, 0)
                transferParams?.setMargins(margin, margin, 0, 0)
            }
            fullscreen -> {
                // 左右のボタンと被らないよう、タイトルは中央の帯に収める
                titleLabel.maxLines = 1
                titleLabel.ellipsize = android.text.TextUtils.TruncateAt.END
                titleParams.setMargins(
                    Ui.dp(this, 150f), Ui.dp(this, 12f), Ui.dp(this, 195f), 0,
                )
                metaParams.setMargins(
                    Ui.dp(this, 150f), Ui.dp(this, 40f), Ui.dp(this, 195f), 0,
                )
                transferParams?.setMargins(Ui.dp(this, 16f), Ui.dp(this, 12f), 0, 0)
                fullscreenParams?.setMargins(0, Ui.dp(this, 12f), Ui.dp(this, 16f), 0)
            }
            else -> {
                // 縦画面は上部ボタンの下にタイトルを置く
                titleLabel.maxLines = 2
                titleParams.setMargins(
                    Ui.dp(this, 16f), Ui.dp(this, 64f), Ui.dp(this, 16f), 0,
                )
                metaParams.setMargins(
                    Ui.dp(this, 16f), Ui.dp(this, 112f), Ui.dp(this, 16f), 0,
                )
                transferParams?.setMargins(Ui.dp(this, 12f), Ui.dp(this, 12f), 0, 0)
                fullscreenParams?.setMargins(0, Ui.dp(this, 12f), Ui.dp(this, 12f), 0)
            }
        }
        titleLabel.layoutParams = titleParams
        metaLabel.layoutParams = metaParams
        transferButton?.let {
            it.layoutParams = transferParams
            it.minHeight = 0
            it.textSize = if (round) 12f else 13.5f
            (it.layoutParams as? FrameLayout.LayoutParams)?.height =
                Ui.dp(this, if (round) 36f else 42f)
        }
        fullscreenButton?.let {
            it.layoutParams = fullscreenParams
            it.minHeight = 0
            it.textSize = 13.5f
            (it.layoutParams as? FrameLayout.LayoutParams)?.height = Ui.dp(this, 42f)
        }
    }

    /**
     * 操作結果の短い表示 (0.9.6)。
     * 丸画面ではToastが巨大化して「シャッフル」の文字が画面を占めたため、
     * 画面内の小さなラベルで出す。メイン画面は従来通りToast。
     */
    private fun showPlayerMessage(text: String) {
        if (!isRoundDisplay()) {
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
            return
        }
        val label = statusLabel ?: run {
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
            return
        }
        label.text = text
        label.visibility = View.VISIBLE
        label.bringToFront()
        handler.removeCallbacks(hideStatusRunnable)
        handler.postDelayed(hideStatusRunnable, 1_800)
        DiagLog.log("player", "操作ラベル表示: $text")
    }

    private fun refreshShuffleRepeatButtons() {
        // 丸画面は小さいチップ表示 (0.6.2)。状態 (ON/OFF・全曲/1曲) は保つ。
        val round = isRoundDisplay()
        shuffleButton?.text =
            (if (round) "🔀" else "🔀 ") + if (Store.shuffle(this)) "ON" else "OFF"
        repeatButton?.text =
            (if (round) "🔁" else "🔁 ") + Store.repeatMode(this).label
    }

    private fun refreshQualityButton() {
        if (!::qualityButton.isInitialized) return
        qualityButton.text =
            if (isRoundDisplay()) quality.label else "画質: ${quality.label}"
    }

    /** シャッフル切替 (0.6.1)。状態は保持し、履歴は捨てる。 */
    private fun toggleShuffle() {
        val next = !Store.shuffle(this)
        Store.setShuffle(this, next)
        PlayQueue.resetShuffleHistory()
        refreshShuffleRepeatButtons()
        TubeMediaSession.refreshModes(this)
        DiagLog.log(
            "queue",
            "シャッフル切替 -> ${if (next) "ON" else "OFF"}" +
                " キュー=${PlayQueue.name} index=${PlayQueue.index}/${PlayQueue.items.size}"
        )
        showPlayerMessage(if (next) "🔀 シャッフルON" else "順番再生")
        showOverlayTemporarily()
    }

    /** リピート切替 (0.6.1): OFF→全曲→1曲。状態は保持する。 */
    private fun toggleRepeat() {
        val next = Store.repeatMode(this).next()
        Store.setRepeatMode(this, next)
        refreshShuffleRepeatButtons()
        TubeMediaSession.refreshModes(this)
        DiagLog.log(
            "queue",
            "リピート切替 -> ${next.label}" +
                " キュー=${PlayQueue.name} index=${PlayQueue.index}/${PlayQueue.items.size}"
        )
        showPlayerMessage("🔁 リピート: ${next.label}")
        showOverlayTemporarily()
    }

    private fun toggleFillMode(reason: String) {
        if (audioOnlyMode) {
            DiagLog.log("player", "音声のみのためフィル切替なし ($reason)")
            return
        }
        fillMode = !fillMode
        Store.setFillMode(this, fillMode)
        DiagLog.log("player", "表示切替 ${if (fillMode) "フィル(全画面)" else "フィット"} ($reason)")
        flashIcon(if (fillMode) "⛶" else "▣")
        detail?.let { fitSurface(it.width, it.height) }
        showOverlayTemporarily()
    }

    private fun cycleQuality() {
        // 画質ボタンは動画画質 (720/480/360) だけを循環する (0.5.2)。
        // 音声のみへの出入りは一発切替ボタンで行う。
        if (audioOnlyMode) {
            lastVideoQuality = lastVideoQuality.nextVideo()
            showPlayerMessage("動画に戻したときの画質: ${lastVideoQuality.label}")
            DiagLog.log("player", "音声のみ中に動画画質設定 -> ${lastVideoQuality.label}")
            return
        }
        quality = quality.nextVideo()
        lastVideoQuality = quality
        Store.setQuality(this, quality)
        refreshQualityButton()
        DiagLog.log("player", "画質切替 -> ${quality.label} pos=${lastKnownPositionMs}ms")
        showPlayerMessage("画質: ${quality.label}")
        resetRecovery("画質切替")
        loadDetail(manual = true, resumeMs = lastKnownPositionMs)
    }

    private fun refreshAudioToggleButton() {
        audioToggleButton?.text = when {
            isRoundDisplay() && audioOnlyMode -> "🎬 動画"
            isRoundDisplay() -> "🎵 音声"
            audioOnlyMode -> "🎬 動画に戻す"
            else -> "🎵 音声のみ"
        }
    }

    /** 動画⇔音声のみの一発切替 (0.5.2)。現在位置を保持する。 */
    private fun toggleAudioOnly() {
        val pos = runCatching { player?.currentPosition ?: lastKnownPositionMs }
            .getOrDefault(lastKnownPositionMs)
        quality = if (audioOnlyMode) {
            lastVideoQuality
        } else {
            if (quality != Quality.AUDIO) lastVideoQuality = quality
            Quality.AUDIO
        }
        Store.setQuality(this, quality)
        refreshQualityButton()
        DiagLog.log(
            "player",
            "音声のみ一発切替 -> ${quality.label} pos=${pos}ms"
        )
        showPlayerMessage(quality.label)
        resetRecovery("音声のみ切替")
        loadDetail(manual = true, resumeMs = pos.coerceAtLeast(0L))
    }

    private fun isRoundDisplay(): Boolean =
        runCatching { display?.displayId }.getOrNull() == RoundLaunch.ROUND_DISPLAY_ID

    private fun refreshFullscreenButton() {
        val button = fullscreenButton ?: return
        // 全画面はメイン画面だけ。丸画面はフィル表示がその役割。
        button.visibility = if (isRoundDisplay()) View.GONE else View.VISIBLE
        button.text = if (fullscreenMode) "⛶ 全画面をやめる" else "⛶ 全画面"
    }

    /**
     * メイン画面の全画面モード (0.5.2): 横向き+没入表示で動画を画面いっぱいに。
     * 丸画面のフィル表示 (円に合わせて切る) とは別物。
     */
    private fun setFullscreenMode(enabled: Boolean, reason: String) {
        if (isRoundDisplay()) {
            DiagLog.log("player", "丸画面のため全画面モードなし ($reason)")
            return
        }
        fullscreenMode = enabled
        // 配置はapplyOverlayLayoutで寄せ直す (0.6.2: シークバーは下部バー内)
        requestedOrientation = if (enabled) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        Ui.fullscreen(this)
        DiagLog.log(
            "player",
            "全画面モード=${if (enabled) "ON (横向き没入)" else "OFF"} ($reason) ${DiagLog.displayInfo(this)}"
        )
        refreshFullscreenButton()
        applyOverlayLayout()
        container.post { applyOverlayLayout() }
        showOverlayTemporarily()
        // 回転後のサイズで映像面を合わせ直す
        detail?.let { d -> container.post { fitSurface(d.width, d.height) } }
    }

    /** MusicモードUI: サムネイルを大きく、映像面を隠す。 */
    private fun applyAudioOnlyUi(result: VideoDetail) {
        refreshAudioToggleButton()
        if (audioOnlyMode) {
            surfaceView.visibility = View.GONE
            backgroundThumb.alpha = 1f
            backgroundThumb.scaleType = ImageView.ScaleType.CENTER_CROP
            titleLabel.textSize = 18f
            DiagLog.log("music", "Musicモード表示")
            // 一時停止で開く場合 (復元等) は通知/サービスも出さない (0.9.3)
            if (!userPaused && !pauseWhenReady && !suppressAutoplay) {
                AudioService.start(this, result.title, result.uploader)
            }
        } else {
            surfaceView.visibility = View.VISIBLE
            backgroundThumb.alpha = 0.35f
            titleLabel.textSize = 15f
            // 動画モードでも画面OFF継続がONならサービスは維持する (0.5.1統合)。
            // OFFの場合だけ止める。
            if (!Store.backgroundAudio(this)) AudioService.stop(this)
        }
    }

    private fun currentItem(): VideoItem {
        val d = detail
        return VideoItem(
            url = videoUrl,
            title = d?.title ?: titleLabel.text.toString(),
            uploader = d?.uploader ?: "",
            durationSec = d?.durationSec ?: -1,
            thumbnailUrl = d?.thumbnailUrl,
            isLive = d?.isLive ?: false,
            uploaderUrl = d?.uploaderUrl ?: PlayQueue.current()
                ?.takeIf { it.url == videoUrl }?.uploaderUrl,
        )
    }

    private fun saveHistoryNow(positionMs: Long) {
        if (videoUrl.isBlank() || detail == null) return
        val durationMs = runCatching { player?.duration ?: 0L }.getOrDefault(0L)
        Store.saveHistory(this, currentItem(), positionMs, durationMs)
    }

    /**
     * 次へ: キュー優先 (シャッフル/リピート込み、0.6.1)、無ければ関連動画。
     * autoAdvance=true は曲の終了時で、リピート1曲が効く。
     * キューが尽きた自動遷移では関連へ行かず停止する。
     */
    private fun navigateNext(reason: String, autoAdvance: Boolean = false) {
        // 復元・一時停止中は終了時の次曲自動送りもしない (0.9.3)
        if (autoAdvance && suppressAutoplay) {
            DiagLog.log("queue", "自動再生抑制中のため次曲へ自動送りしない")
            AudioService.stop(this)
            updateMediaState(force = true)
            return
        }
        val shuffle = Store.shuffle(this)
        val repeat = Store.repeatMode(this)
        val advance = PlayQueue.peekNext(shuffle, repeat, autoAdvance)
        if (advance != null) {
            DiagLog.log(
                "queue",
                "次へ ($reason) 選択=${advance.reason}" +
                    " index=${PlayQueue.index}->${advance.newIndex}/${PlayQueue.items.size}" +
                    " シャッフル=${if (shuffle) "ON" else "OFF"} リピート=${repeat.label}"
            )
            if (advance.newIndex == PlayQueue.index) {
                // リピート1曲など、同じ曲を最初から
                replayCurrent(advance.reason)
                return
            }
            PlayQueue.commitNext(advance, shuffle)
            switchTo(advance.item, reason)
            return
        }
        if (autoAdvance && PlayQueue.items.isNotEmpty()) {
            DiagLog.log(
                "queue",
                "連続再生終了: 次曲なし (リピート=${repeat.label}、" +
                    "シャッフル=${if (shuffle) "ON" else "OFF"}、" +
                    "index=${PlayQueue.index}/${PlayQueue.items.size})"
            )
            AudioService.stop(this)
            flashIcon("⏹")
            showOverlayTemporarily()
            updateMediaState(force = true)
            return
        }
        if (relatedItems.isEmpty()) {
            DiagLog.log(
                "player",
                "次へ ($reason) だが関連動画が" + if (relatedLoaded) "無い" else "読み込み中"
            )
            showPlayerMessage(
                if (relatedLoaded) "関連動画がありません" else "関連動画を読み込み中…"
            )
            flashIcon("🚫")
            return
        }
        relatedIndex = (relatedIndex + 1).coerceAtMost(relatedItems.lastIndex)
        DiagLog.log("player", "関連動画へ ($reason) index=$relatedIndex/${relatedItems.size}")
        switchTo(relatedItems[relatedIndex], reason)
    }

    /** 同じ曲を最初から再生する (リピート1曲など)。 */
    private fun replayCurrent(reason: String) {
        val p = player ?: return
        completed = false
        userPaused = false
        pauseWhenReady = false
        suppressAutoplay = false
        mediaStopped = false
        runCatching {
            p.seekTo(0L)
            p.play()
        }
        if (audioOnlyMode || Store.backgroundAudio(this)) {
            detail?.let { AudioService.start(this, it.title, it.uploader) }
        }
        updateMediaState(force = true)
        lastProgressAtMs = SystemClock.elapsedRealtime()
        DiagLog.log("queue", "同じ曲を最初から ($reason) index=${PlayQueue.index}")
        flashIcon("🔁")
        showOverlayTemporarily()
    }

    /** 前へ: キュー優先 (シャッフル中は辿ってきた履歴)、無ければ戻り履歴。 */
    private fun navigatePrevious(reason: String) {
        val shuffle = Store.shuffle(this)
        val repeat = Store.repeatMode(this)
        val advance = PlayQueue.peekPrevious(shuffle, repeat)
        if (advance != null) {
            DiagLog.log(
                "queue",
                "前へ ($reason) 選択=${advance.reason}" +
                    " index=${PlayQueue.index}->${advance.newIndex}/${PlayQueue.items.size}" +
                    " シャッフル=${if (shuffle) "ON" else "OFF"} リピート=${repeat.label}"
            )
            PlayQueue.commitPrevious(advance, shuffle)
            switchTo(advance.item, reason, pushBack = false)
            return
        }
        val prev = backStack.removeLastOrNull()
        if (prev == null) {
            DiagLog.log("player", "前へ ($reason) だが戻り先が無い")
            showPlayerMessage("戻る動画がありません")
            flashIcon("🚫")
            return
        }
        DiagLog.log("player", "前の動画へ ($reason)")
        switchTo(prev, reason, pushBack = false)
    }

    private fun switchTo(
        item: VideoItem,
        reason: String,
        pushBack: Boolean = true,
        autoplay: Boolean = true,
    ) {
        saveHistoryNow(lastKnownPositionMs)
        if (pushBack && videoUrl.isNotBlank() && videoUrl != item.url) {
            backStack.add(currentItem())
        }
        videoUrl = item.url
        detail = null
        titleLabel.text = item.title
        metaLabel.text = item.uploader
        refreshSubscribeButton()
        // 明示操作でない切替 (復元等) は一時停止のまま開く (0.9.3)
        pauseWhenReady = !autoplay
        suppressAutoplay = !autoplay
        userPaused = !autoplay
        mediaStopped = false
        TubeMediaSession.updateMetadata(
            title = item.title,
            artist = item.uploader,
            durationMs = if (item.durationSec > 0) item.durationSec * 1000L else -1L,
            mediaId = item.url,
            artUrl = item.thumbnailUrl,
        )
        updateMediaState(force = true)
        ThumbLoader.load(item.thumbnailUrl) { bitmap ->
            if (bitmap != null) backgroundThumb.setImageBitmap(bitmap)
        }
        resetRecovery("動画切替")
        completed = false
        tapAtMs = SystemClock.elapsedRealtime()
        showOverlayTemporarily()
        DiagLog.log("player", "動画切替 ($reason) host=${DiagLog.hostOf(item.url)}")
        loadDetail(resumeMs = 0L)
    }

    /** 現在の動画のチャンネル情報。詳細未取得時はキュー側の情報で代用。 */
    private fun currentChannel(): ChannelSub? {
        val d = detail
        val url = d?.uploaderUrl ?: PlayQueue.current()
            ?.takeIf { it.url == videoUrl }?.uploaderUrl
        if (url.isNullOrBlank()) return null
        val name = d?.uploader?.takeIf { it.isNotBlank() }
            ?: PlayQueue.current()?.takeIf { it.url == videoUrl }?.uploader
            ?: ""
        return ChannelSub(url, name, d?.uploaderAvatarUrl, System.currentTimeMillis())
    }

    private fun refreshSubscribeButton() {
        val button = subscribeButton ?: return
        val channel = currentChannel()
        val subscribed = Store.isSubscribed(this, channel?.url)
        button.text = when {
            isRoundDisplay() && subscribed -> "🔕 解除"
            isRoundDisplay() -> "🔔 登録"
            subscribed -> "🔕 登録解除"
            else -> "🔔 チャンネル登録"
        }
        button.alpha = if (channel == null) 0.5f else 1f
    }

    /** チャンネル登録/解除 (0.7)。 */
    private fun toggleSubscribe() {
        val channel = currentChannel()
        if (channel == null) {
            showPlayerMessage("チャンネル情報を取得中です")
            return
        }
        if (Store.isSubscribed(this, channel.url)) {
            Store.unsubscribe(this, channel.url)
            showPlayerMessage("「${channel.name}」の登録を解除しました")
        } else {
            Store.subscribe(this, channel)
            showPlayerMessage("「${channel.name}」を登録しました")
        }
        refreshSubscribeButton()
        showOverlayTemporarily()
    }

    private fun showAddToPlaylistDialog() {
        val item = currentItem()
        val lists = Store.playlists(this)
        val names = lists.map { "${it.name} (${it.items.size}件)" } + "＋ 新しいリストを作る"
        AlertDialog.Builder(this)
            .setTitle("再生リストに追加")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == lists.size) {
                    val created = Store.createPlaylist(this, "再生リスト${lists.size + 1}")
                    Store.addToPlaylist(this, created.id, item)
                    showPlayerMessage("「${created.name}」に追加しました")
                } else {
                    val added = Store.addToPlaylist(this, lists[which].id, item)
                    showPlayerMessage(
                        if (added) "「${lists[which].name}」に追加しました" else "既に入っています"
                    )
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
            .also { dialog ->
                // 丸画面ではダイアログの文字も巨大化するため小さくする (0.9.6)
                if (isRoundDisplay()) Ui.shrinkDialogText(dialog, this)
            }
    }

    // ---- 0.9: 外部操作 (MediaSession経由。音声コマンド・メディアボタン) ----

    /** 現在の再生状態をメイン/丸の再生中バーへ公開する (0.9.5)。 */
    private fun publishNowPlaying() {
        if (mediaStopped || videoUrl.isBlank()) {
            publishNowPlaying(null)
            return
        }
        val p = player
        publishNowPlaying(
            NowPlaying(
                url = videoUrl,
                title = detail?.title ?: titleLabel.text.toString(),
                uploader = detail?.uploader ?: "",
                thumbnailUrl = detail?.thumbnailUrl,
                isPlaying = p?.let { runCatching { it.isPlaying }.getOrDefault(false) } ?: false,
                playWhenReady = p?.let {
                    runCatching { it.playWhenReady }.getOrDefault(false)
                } ?: false,
                userPaused = userPaused,
                positionMs = p?.let {
                    runCatching { it.currentPosition }.getOrDefault(lastKnownPositionMs)
                }?.coerceAtLeast(0L) ?: lastKnownPositionMs,
                durationMs = p?.let { runCatching { it.duration }.getOrDefault(-1L) } ?: -1L,
                audioOnly = audioOnlyMode,
                ownerDisplayId = runCatching { display?.displayId }.getOrNull() ?: -1,
            )
        )
    }

    /** 現在の再生状態をMediaSessionへ出す。位置更新は内部で間引く。 */
    private fun updateMediaState(force: Boolean = false) {
        publishNowPlaying()
        val p = player
        val state = when {
            mediaStopped -> PlaybackState.STATE_STOPPED
            p == null -> PlaybackState.STATE_BUFFERING
            completed || playbackState == Player.STATE_ENDED ->
                PlaybackState.STATE_PAUSED
            runCatching { p.isPlaying }.getOrDefault(false) ->
                PlaybackState.STATE_PLAYING
            userPaused -> PlaybackState.STATE_PAUSED
            playbackState == Player.STATE_BUFFERING ||
                playbackState == Player.STATE_IDLE ->
                PlaybackState.STATE_BUFFERING
            runCatching { p.playWhenReady }.getOrDefault(false) ->
                PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        val positionMs = p?.let {
            runCatching { it.currentPosition }.getOrDefault(lastKnownPositionMs)
        } ?: lastKnownPositionMs
        val bufferedMs = p?.let {
            runCatching { it.bufferedPosition }.getOrDefault(bufferedPositionMs)
        } ?: bufferedPositionMs
        TubeMediaSession.updateState(
            state, positionMs, bufferedMs,
            if (state == PlaybackState.STATE_PLAYING) 1f else 0f,
            force = force,
        )
    }

    private fun updateMediaMetadata(videoDetail: VideoDetail) {
        TubeMediaSession.updateMetadata(
            title = videoDetail.title,
            artist = videoDetail.uploader,
            durationMs = if (videoDetail.durationSec > 0) {
                videoDetail.durationSec * 1000L
            } else -1L,
            mediaId = videoUrl,
            artUrl = videoDetail.thumbnailUrl,
        )
    }

    /**
     * 一覧タップで引き継いだプレイヤーを再生する (0.9)。
     * 終了状態なら続き位置 (無ければ先頭) へ戻してから再生する。
     * 一時停止状態ならその位置から再開する。
     */
    private fun playOnOpen(resumeMs: Long) {
        val p = player ?: return
        val ended = completed || playbackState == Player.STATE_ENDED
        DiagLog.log(
            "player",
            "一覧タップで再生 playWhenReady=${p.playWhenReady} ended=$ended resume=${resumeMs}ms"
        )
        if (ended) {
            val duration = runCatching { p.duration }.getOrDefault(-1L)
            val target = when {
                resumeMs <= 0L -> 0L
                duration > 0 && resumeMs >= duration - 5_000L -> 0L
                else -> resumeMs
            }
            runCatching { p.seekTo(target) }
            completed = false
            lastKnownPositionMs = target
        }
        mediaPlay()
    }

    /** 外部からの再生/再開。読み込み中なら開始時に再生する。 */
    fun mediaPlay() {
        pauseWhenReady = false
        suppressAutoplay = false
        mediaStopped = false
        userPaused = false
        val p = player
        if (p == null) {
            updateMediaState(force = true)
            return
        }
        runCatching {
            if (playbackState == Player.STATE_ENDED || completed) {
                p.seekTo(0L)
                completed = false
            }
            p.play()
        }.onFailure {
            DiagLog.log("media", "再生失敗 ${it.javaClass.simpleName}: ${it.message}")
        }
        if (audioOnlyMode || Store.backgroundAudio(this)) {
            detail?.let { d ->
                if (AudioService.running) {
                    AudioService.update(d.title, d.uploader, playing = true)
                } else {
                    AudioService.start(this, d.title, d.uploader)
                }
            }
        }
        lastProgressAtMs = SystemClock.elapsedRealtime()
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)
        flashIcon("▶")
        updateMediaState(force = true)
    }

    /**
     * 外部からの一時停止。裏再生中はフォアグラウンドサービスを止めない
     * (止めるとプロセスごと消えて、音声での再開ができなくなるため)。
     * 通知だけ「一時停止中」に書き換える。
     */
    fun mediaPause() {
        val p = player
        if (p == null || (!prepared && playbackState != Player.STATE_BUFFERING)) {
            pauseWhenReady = true
        }
        runCatching { p?.pause() }
        userPaused = true
        suppressAutoplay = true
        if (AudioService.running) {
            detail?.let { AudioService.update(it.title, it.uploader, playing = false) }
        }
        flashIcon("⏸")
        updateMediaState(force = true)
    }

    /** 外部からの停止。一時停止+サービス終了。セッション自体は残す。 */
    fun mediaStop() {
        pauseWhenReady = false
        suppressAutoplay = true
        runCatching { player?.pause() }
        userPaused = true
        mediaStopped = true
        AudioService.stop(this)
        flashIcon("⏹")
        updateMediaState(force = true)
    }

    fun mediaTogglePlayPause() {
        val p = player
        if (p != null && (runCatching { p.isPlaying || p.playWhenReady }
                .getOrDefault(false)) && !userPaused
        ) {
            mediaPause()
        } else {
            mediaPlay()
        }
    }

    /** 外部からの次へ。既存の次遷移 (キュー/関連動画) をそのまま使う。 */
    fun mediaNext() {
        mediaStopped = false
        navigateNext("外部操作")
    }

    /** 外部からの前へ。既存の前遷移 (キュー履歴/戻り履歴) をそのまま使う。 */
    fun mediaPrevious() {
        mediaStopped = false
        navigatePrevious("外部操作")
    }

    fun mediaSeekTo(positionMs: Long) {
        val p = player ?: return
        val target = positionMs.coerceAtLeast(0L)
        runCatching { p.seekTo(target) }
        lastKnownPositionMs = target
        lastProgressAtMs = SystemClock.elapsedRealtime()
        updateMediaState(force = true)
    }

    fun mediaSeekBy(deltaMs: Long) {
        val p = player ?: return
        val current = runCatching { p.currentPosition }
            .getOrDefault(lastKnownPositionMs)
        val duration = runCatching { p.duration }.getOrDefault(-1L)
        var target = (current + deltaMs).coerceAtLeast(0L)
        if (duration > 0) target = target.coerceAtMost(duration)
        mediaSeekTo(target)
    }

    /** 外部からのキュー選択。既存の動画切替経路を使う。 */
    fun mediaSkipToQueueItem(index: Int) {
        val item = PlayQueue.items.getOrNull(index) ?: run {
            DiagLog.log("media", "キュー選択 index=$index は範囲外")
            return
        }
        mediaStopped = false
        if (index == PlayQueue.index) {
            replayCurrent("外部操作: キュー選択")
            return
        }
        PlayQueue.index = index
        switchTo(item, "外部操作: キュー選択", pushBack = false)
    }

    /** 外部からのリピート指定。保存先はUIと同じStore、ボタン表示も追随する。 */
    fun mediaSetRepeatMode(mode: RepeatMode) {
        Store.setRepeatMode(this, mode)
        refreshShuffleRepeatButtons()
        TubeMediaSession.refreshModes(this)
        DiagLog.log(
            "queue",
            "リピート外部指定 -> ${mode.label}" +
                " キュー=${PlayQueue.name} index=${PlayQueue.index}/${PlayQueue.items.size}"
        )
    }

    fun mediaCycleRepeatMode() {
        mediaSetRepeatMode(Store.repeatMode(this).next())
    }

    /** 外部からのシャッフル指定。保存先はUIと同じStore。 */
    fun mediaSetShuffle(enabled: Boolean) {
        Store.setShuffle(this, enabled)
        PlayQueue.resetShuffleHistory()
        refreshShuffleRepeatButtons()
        TubeMediaSession.refreshModes(this)
        DiagLog.log(
            "queue",
            "シャッフル外部指定 -> ${if (enabled) "ON" else "OFF"}" +
                " キュー=${PlayQueue.name} index=${PlayQueue.index}/${PlayQueue.items.size}"
        )
    }

    fun mediaToggleShuffle() {
        mediaSetShuffle(!Store.shuffle(this))
    }

    // ---- 0.6: 画面移行 (メイン⇔丸画面で再生継続) ----

    /** 現在の再生状態をセッションへ書き戻す (移行・関連取得完了時など)。 */
    private fun syncSession() {
        val sess = session ?: return
        if (sess.owner !== this) return
        sess.videoUrl = videoUrl
        sess.detail = detail
        sess.quality = quality
        sess.lastVideoQuality = lastVideoQuality
        sess.audioOnlyMode = audioOnlyMode
        sess.relatedItems = relatedItems
        sess.relatedIndex = relatedIndex
        sess.relatedLoaded = relatedLoaded
        sess.backStack = backStack.toList()
        sess.recoveryAttempts = recoveryAttempts
        sess.recoverySteps = recoverySteps
        sess.recoveryStepIndex = recoveryStepIndex
        sess.recoveryResumeMs = recoveryResumeMs
        sess.prepared = prepared
        sess.userPaused = userPaused
        sess.completed = completed
        sess.lastKnownPositionMs = lastKnownPositionMs
    }

    /**
     * 既存セッションのExoPlayerをこの画面で引き継ぐ。
     * 情報取得・prepareをやり直さないため、音声も映像も途切れず継続する。
     * 画質・音声のみ・キュー (PlayQueueは共有)・関連動画もそのまま。
     */
    private fun tryAdoptSession(): Boolean {
        val sess = session ?: return false
        val exo = sess.player
        if (sess.videoUrl != videoUrl) {
            DiagLog.log("player", "画面移行: セッションの動画が違うため引き継がない")
            return false
        }
        if (exo.playbackState == Player.STATE_IDLE) {
            DiagLog.log("player", "画面移行: セッションがIDLEのため引き継がない")
            return false
        }
        player = exo
        detail = sess.detail
        quality = sess.quality
        lastVideoQuality = sess.lastVideoQuality
        audioOnlyMode = sess.audioOnlyMode
        relatedItems = sess.relatedItems
        relatedIndex = sess.relatedIndex
        relatedLoaded = sess.relatedLoaded
        backStack.clear()
        backStack.addAll(sess.backStack)
        recoveryAttempts = sess.recoveryAttempts
        recoverySteps = sess.recoverySteps
        recoveryStepIndex = sess.recoveryStepIndex
        recoveryResumeMs = sess.recoveryResumeMs
        prepared = sess.prepared
        userPaused = sess.userPaused
        completed = sess.completed
        playbackState = exo.playbackState
        lastKnownPositionMs = runCatching { exo.currentPosition }.getOrDefault(sess.lastKnownPositionMs)
        bufferedPositionMs = runCatching { exo.bufferedPosition }.getOrDefault(lastKnownPositionMs)
        bufferingPercent = runCatching { exo.bufferedPercentage }.getOrDefault(0)
        wasPlayingBeforePause = exo.isPlaying
        val now = SystemClock.elapsedRealtime()
        lastProgressAtMs = now
        lastBufferedProgressAtMs = now
        // リスナーを旧画面からこの画面へ付け替える
        sess.listener?.let { runCatching { exo.removeListener(it) } }
        exo.addListener(playerListener)
        sess.listener = playerListener
        sess.owner = this
        sess.transferring = false
        activeRef = java.lang.ref.WeakReference(this)
        // UI復元
        detail?.let { d ->
            titleLabel.text = d.title
            metaLabel.text = "${d.uploader} / ${d.streamLabel}" + if (d.isLive) " / LIVE" else ""
            ThumbLoader.load(d.thumbnailUrl) { bitmap ->
                if (bitmap != null) backgroundThumb.setImageBitmap(bitmap)
            }
            applyAudioOnlyUi(d)
            container.post { fitSurface(d.width, d.height) }
        }
        refreshQualityButton()
        refreshAudioToggleButton()
        refreshTransferButton()
        if (surfaceReady && !audioOnlyMode) {
            runCatching { exo.setVideoSurfaceView(surfaceView) }
        }
        if (prepared) loadingView.visibility = View.GONE
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)
        updateProgress()
        showOverlayTemporarily()
        DiagLog.log(
            "player",
            "画面移行: プレイヤー引き継ぎ成功 pos=${lastKnownPositionMs}ms" +
                " state=$playbackState playWhenReady=${exo.playWhenReady}" +
                " 画質=${quality.label} audioOnly=$audioOnlyMode 関連=${relatedItems.size}件" +
                " ${DiagLog.displayInfo(this)} (再バッファなし)"
        )
        // MediaSessionは作り直さず、宛先と表示だけこの画面へ付け替える (0.9)
        TubeMediaSession.ensure(this, this)
        detail?.let { updateMediaMetadata(it) }
        updateMediaState(force = true)
        return true
    }

    private fun refreshTransferButton() {
        val button = transferButton ?: return
        button.text = if (isRoundDisplay()) "▣ メインへ" else "● 丸画面へ"
    }

    /**
     * 反対側の画面へ再生を継続したまま移る。
     * 新しいPlayerActivityを対象displayへ起動し、セッションを引き継がせる。
     * この画面は終了するが、移行中フラグで一時停止・解放を止める。
     */
    private fun transferToOtherDisplay(reason: String) {
        val onRound = isRoundDisplay()
        val targetDisplayId = if (onRound) 0 else RoundLaunch.ROUND_DISPLAY_ID
        if (!onRound) {
            val displayManager = getSystemService(android.hardware.display.DisplayManager::class.java)
            val roundDisplay = runCatching {
                displayManager?.getDisplay(RoundLaunch.ROUND_DISPLAY_ID)
            }.getOrNull()
            if (roundDisplay == null) {
                DiagLog.log("player", "画面移行: 丸画面 (displayId=2) が無いため移れない ($reason)")
                showPlayerMessage("丸画面が見つかりません")
                return
            }
        }
        syncSession()
        val sess = session
        if (sess == null || player == null) {
            DiagLog.log("player", "画面移行: セッションが無いため移れない ($reason)")
            showPlayerMessage("再生中のみ移れます")
            return
        }
        sess.transferring = true
        val pos = runCatching { player?.currentPosition ?: lastKnownPositionMs }
            .getOrDefault(lastKnownPositionMs)
        DiagLog.log(
            "player",
            "画面移行: ${if (onRound) "丸画面->メイン" else "メイン->丸画面"} ($reason)" +
                " pos=${pos}ms playWhenReady=${player?.playWhenReady}"
        )
        saveHistoryNow(pos)
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(EXTRA_URL, videoUrl)
            putExtra(EXTRA_TITLE, detail?.title)
            putExtra(EXTRA_THUMBNAIL, detail?.thumbnailUrl)
            putExtra(EXTRA_RESUME_MS, pos)
            putExtra(EXTRA_TAP_MS, SystemClock.elapsedRealtime())
            putExtra(EXTRA_CONTINUE, true)
            putExtra(EXTRA_LAUNCH_ROUTE, "画面移行")
            // セッションを引き継げなかった場合に、移行前に再生中だった
            // ときだけ再開するための印 (0.9.3)
            putExtra(
                EXTRA_PLAY_ON_OPEN,
                runCatching { player?.playWhenReady }.getOrDefault(false),
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val options = if (onRound) {
            android.app.ActivityOptions.makeBasic().setLaunchDisplayId(0)
        } else {
            RoundLaunch.options()
        }
        runCatching { startActivity(intent, options.toBundle()) }
            .onFailure {
                DiagLog.log(
                    "player",
                    "画面移行: 起動失敗 ${it.javaClass.simpleName}: ${it.message} -> 通常起動で継続を試みる"
                )
                runCatching { startActivity(intent) }
            }
        // 旧画面を閉じる。onPause/onDestroyは移行中フラグを見て
        // 一時停止・プレイヤー解放・サービス停止をしない。
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::volumeKeys.isInitialized && volumeKeys.dispatch(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        foreground = false
        // 画面移行中・引き継ぎ済みの旧画面は再生を止めない (0.6)
        val sess = session
        if (sess != null && (sess.transferring || sess.owner !== this)) {
            DiagLog.log(
                "player",
                "onPause (画面移行のため一時停止しない) pos=${lastKnownPositionMs}ms"
            )
            handler.removeCallbacks(progressTicker)
            super.onPause()
            return
        }
        // (移行でない通常のonPauseは下で外部表示も更新する)
        syncSession()
        val p = player
        wasPlayingBeforePause = prepared && runCatching { p?.isPlaying == true }.getOrDefault(false)
        DiagLog.log(
            "player",
            "onPause pos=${lastKnownPositionMs}ms wasPlaying=$wasPlayingBeforePause" +
                " finishing=$isFinishing 自動再生抑制=$suppressAutoplay"
        )
        saveHistoryNow(lastKnownPositionMs)
        // 画面OFF/フリップ閉じ/裏へ回っても、設定ONなら音声だけ継続する (0.5.1)。
        // 動画モードでも同じ。映像面はsurface破棄で外れ、音声だけが流れる。
        val keepAudio = wasPlayingBeforePause && !userPaused && !isFinishing &&
            (audioOnlyMode || Store.backgroundAudio(this))
        if (keepAudio) {
            backgroundPlaying = true
            DiagLog.log(
                "music",
                "画面OFF/裏でも音声継続 pos=${lastKnownPositionMs}ms audioOnly=$audioOnlyMode"
            )
            detail?.let { AudioService.start(this, it.title, it.uploader) }
            // 停滞検知と履歴保存のため進捗tickerは回し続ける
        } else {
            backgroundPlaying = false
            if (wasPlayingBeforePause) {
                runCatching { p?.pause() }
                AudioService.stop(this)
            }
            handler.removeCallbacks(progressTicker)
        }
        updateMediaState(force = true)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 全画面中は戻る操作で全画面解除だけする (0.5.2)
        if (fullscreenMode) {
            setFullscreenMode(false, "戻る操作")
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        CrashLog.currentScreen = "プレイヤー画面"
        Ui.fullscreen(this)
        Ui.forceRoundWindow(this)
        refreshFullscreenButton()
        refreshAudioToggleButton()
        refreshTransferButton()
        refreshShuffleRepeatButtons()
        container.post { applyOverlayLayout() }
        DiagLog.log("player", "onResume ${DiagLog.displayInfo(this)}")
        if (backgroundPlaying) {
            // 音声継続から復帰: 映像面を付け直してそのまま再生を続ける
            backgroundPlaying = false
            DiagLog.log("music", "復帰: 映像を再接続 pos=${lastKnownPositionMs}ms")
            if (surfaceReady && !audioOnlyMode) {
                runCatching { player?.setVideoSurfaceView(surfaceView) }
            }
            if (prepared && !userPaused && !suppressAutoplay) runCatching { player?.play() }
            lastProgressAtMs = SystemClock.elapsedRealtime()
            handler.removeCallbacks(progressTicker)
            handler.post(progressTicker)
        } else if (wasPlayingBeforePause && prepared && !suppressAutoplay) {
            runCatching { player?.play() }
            lastProgressAtMs = SystemClock.elapsedRealtime()
            handler.removeCallbacks(progressTicker)
            handler.post(progressTicker)
        }
        showOverlayTemporarily()
        refreshShuffleRepeatButtons()
        updateMediaState(force = true)
    }

    override fun onDestroy() {
        DiagLog.log("player", "onDestroy pos=${lastKnownPositionMs}ms")
        handler.removeCallbacks(progressTicker)
        // 画面移行で引き継がれた旧画面は、プレイヤーもサービスも止めない (0.6)
        val sess = session
        val handedOff = sess != null && sess.player === player &&
            (sess.transferring || sess.owner !== this)
        if (handedOff) {
            DiagLog.log("player", "onDestroy (画面移行のためプレイヤーは継続)")
            publishNowPlaying()
        } else {
            saveHistoryNow(lastKnownPositionMs)
            AudioService.stop(this)
            if (AudioService.onStopRequest != null) AudioService.onStopRequest = null
            // 画面移行 (handedOff) ではセッションを壊さない (0.9)
            TubeMediaSession.releaseIfOwner(this)
            releasePlayer()
        }
        if (activeRef?.get() === this) activeRef = null
        super.onDestroy()
        // 二重生成防止: 既存プレイヤーの終了を待っていた起動があればここで実行
        pendingAfterDestroy?.let {
            pendingAfterDestroy = null
            runCatching { it() }
        }
    }

    private fun releasePlayer() {
        if (session?.player === player) session = null
        if (nowPlaying?.url == videoUrl) publishNowPlaying(null)
        player?.let {
            runCatching { it.removeListener(playerListener) }
            runCatching { it.clearVideoSurfaceView(surfaceView) }
            runCatching { it.stop() }
            it.release()
        }
        player = null
        prepared = false
        playbackState = Player.STATE_IDLE
    }
}

/** 円の縁に沿う進捗アーク。真上から時計回りに伸びる。 */
class ProgressArcView(context: android.content.Context) : View(context) {

    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(70, 255, 255, 255)
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Ui.ACCENT
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val stroke = Ui.dp(context, 5f).toFloat()
        trackPaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke
        val inset = stroke / 2f + Ui.dp(context, 2f)
        val rect = RectF(inset, inset, width - inset, height - inset)
        // 正方形でない画面では短辺に合わせた円にする
        val side = minOf(width, height).toFloat()
        val left = (width - side) / 2f + inset
        val top = (height - side) / 2f + inset
        rect.set(left, top, left + side - inset * 2, top + side - inset * 2)
        canvas.drawArc(rect, -90f, 360f, false, trackPaint)
        if (fraction > 0f) {
            canvas.drawArc(rect, -90f, 360f * fraction, false, progressPaint)
        }
    }
}
