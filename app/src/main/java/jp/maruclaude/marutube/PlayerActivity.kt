package jp.maruclaude.marutube

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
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
import android.widget.TextView
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * プレイヤー (0.1): Android標準 MediaPlayer + SurfaceView、一体型ストリーム再生。
 * フィット表示 (横幅いっぱい、上下はぼかし背景+タイトル)、縁の進捗アークで表示/シーク。
 * 720p分離型の0.3で Media3 ExoPlayer へ移行予定。
 */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_THUMBNAIL = "thumbnail"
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
    private lateinit var errorView: LinearLayout
    private lateinit var errorLabel: TextView
    private var lastErrorReport: String? = null

    private var player: MediaPlayer? = null
    private var detail: VideoDetail? = null
    private var videoUrl: String = ""
    private var prepared = false
    private var wasPlayingBeforePause = false
    private var surfaceReady = false
    private var pendingStreamUrl: String? = null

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
        videoUrl = intent?.getStringExtra(EXTRA_URL) ?: ""
        setContentView(buildLayout())
        Ui.fullscreen(this)

        val initialTitle = intent?.getStringExtra(EXTRA_TITLE)
        if (!initialTitle.isNullOrBlank()) titleLabel.text = initialTitle
        ThumbLoader.load(intent?.getStringExtra(EXTRA_THUMBNAIL)) { bitmap ->
            if (bitmap != null) backgroundThumb.setImageBitmap(bitmap)
        }
        loadDetail()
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
                player?.setSurface(holder.surface)
                pendingStreamUrl?.let { startPlayback(it) }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                player?.setSurface(null)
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
        overlay.addView(timeLabel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { setMargins(margin, 0, margin, margin + Ui.dp(this@PlayerActivity, 30f)) })

        val backButton = Ui.button(this, "⌂ 戻る").apply {
            setOnClickListener { finish() }
        }
        overlay.addView(backButton, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44f),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { setMargins(0, 0, 0, margin) })

        container.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )

        loadingView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(ProgressBar(this@PlayerActivity))
            addView(Ui.label(this@PlayerActivity, "読み込み中…", 15f).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@PlayerActivity, 10f), 0, 0)
            })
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
            addView(Ui.button(this@PlayerActivity, "もう一度", accent = true).apply {
                setOnClickListener { loadDetail() }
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

        installGestures()
        return container
    }

    private fun installGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                togglePlayPause()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val p = player ?: return true
                if (!prepared) return true
                val deltaMs = if (e.x < container.width / 2f) -10_000 else 10_000
                val target = (p.currentPosition + deltaMs)
                    .coerceIn(0, if (p.duration > 0) p.duration else Int.MAX_VALUE)
                p.seekTo(target)
                flashIcon(if (deltaMs < 0) "⏪" else "⏩")
                updateProgress()
                return true
            }
        })

        var arcSeeking = false
        container.setOnTouchListener { _, event ->
            val cx = container.width / 2f
            val cy = container.height / 2f
            val radius = minOf(container.width, container.height) / 2f
            val dist = hypot(event.x - cx, event.y - cy)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    arcSeeking = dist > radius * 0.80f && prepared
                    if (arcSeeking) seekByAngle(event.x - cx, event.y - cy)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (arcSeeking) seekByAngle(event.x - cx, event.y - cy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (arcSeeking) {
                        arcSeeking = false
                        return@setOnTouchListener true
                    }
                }
            }
            if (arcSeeking) true else detector.onTouchEvent(event)
        }
    }

    /** 円の縁の角度 (真上=0、時計回り) を再生位置の割合に変換してシーク。 */
    private fun seekByAngle(dx: Float, dy: Float) {
        val p = player ?: return
        if (!prepared || p.duration <= 0) return
        var fraction = (atan2(dx.toDouble(), -dy.toDouble()) / (2 * Math.PI)).toFloat()
        if (fraction < 0) fraction += 1f
        p.seekTo((fraction * p.duration).toInt())
        arcView.fraction = fraction
        updateTimeLabel()
    }

    private fun loadDetail() {
        loadingView.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        if (videoUrl.isBlank()) {
            showError("動画URLがありません", "再生開始")
            return
        }
        YouTubeRepository.video(videoUrl) { result, error ->
            if (isFinishing || isDestroyed) return@video
            if (error != null || result == null) {
                showError(error?.summary ?: "動画情報の取得に失敗しました", "動画情報取得: $videoUrl", error?.detail)
                return@video
            }
            detail = result
            titleLabel.text = result.title
            metaLabel.text = "${result.uploader} / ${result.streamLabel}" +
                if (result.isLive) " / LIVE" else ""
            ThumbLoader.load(result.thumbnailUrl) { bitmap: Bitmap? ->
                if (bitmap != null) backgroundThumb.setImageBitmap(bitmap)
            }
            if (surfaceReady) startPlayback(result.streamUrl) else pendingStreamUrl = result.streamUrl
        }
    }

    private fun startPlayback(streamUrl: String) {
        pendingStreamUrl = null
        releasePlayer()
        prepared = false
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            mp.setSurface(surfaceView.holder.surface)
            mp.setDataSource(streamUrl)
            mp.setOnPreparedListener { preparedPlayer ->
                runCatching {
                    prepared = true
                    loadingView.visibility = View.GONE
                    fitSurface(preparedPlayer.videoWidth, preparedPlayer.videoHeight)
                    preparedPlayer.start()
                    flashIcon("▶")
                    handler.removeCallbacks(progressTicker)
                    handler.post(progressTicker)
                }.onFailure { e ->
                    showError(
                        "再生開始に失敗: ${e.javaClass.simpleName} ${e.message}",
                        "再生開始: $videoUrl",
                        "${e.javaClass.name}: ${e.message}",
                    )
                }
            }
            mp.setOnVideoSizeChangedListener { _, w, h -> fitSurface(w, h) }
            mp.setOnCompletionListener {
                flashIcon("⏹")
                updateProgress()
            }
            mp.setOnErrorListener { _, what, extra ->
                prepared = false
                handler.removeCallbacks(progressTicker)
                showError(
                    "プレイヤーエラー (what=$what, extra=$extra)。一体型ストリームを再生できませんでした",
                    "再生: $videoUrl",
                )
                true
            }
            mp.prepareAsync()
        } catch (e: Throwable) {
            showError(
                "再生開始に失敗: ${e.javaClass.simpleName} ${e.message}",
                "再生開始: $videoUrl",
                "${e.javaClass.name}: ${e.message}",
            )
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
        val scale = minOf(w.toFloat() / vw, h.toFloat() / vh)
        val params = surfaceView.layoutParams as FrameLayout.LayoutParams
        params.width = (vw * scale).toInt()
        params.height = (vh * scale).toInt()
        params.gravity = Gravity.CENTER
        surfaceView.layoutParams = params
    }

    private fun togglePlayPause() {
        val p = player ?: return
        if (!prepared) return
        if (p.isPlaying) {
            p.pause()
            flashIcon("⏸")
        } else {
            p.start()
            flashIcon("▶")
        }
    }

    private fun flashIcon(icon: String) {
        centerIcon.text = icon
        centerIcon.alpha = 1f
        centerIcon.animate().cancel()
        centerIcon.animate().alpha(0f).setStartDelay(450).setDuration(400).start()
    }

    private fun updateProgress() {
        val p = player ?: return
        runCatching {
            if (prepared && p.duration > 0) {
                arcView.fraction = p.currentPosition.toFloat() / p.duration
            }
            updateTimeLabel()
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
        timeLabel.text = "$current / $total"
    }

    private fun showError(text: String, operation: String = "再生", detail: String? = null) {
        loadingView.visibility = View.GONE
        errorLabel.text = text
        lastErrorReport = Ui.errorReport(this, operation, text, detail)
        errorView.visibility = View.VISIBLE
        errorView.bringToFront()
    }

    override fun onPause() {
        super.onPause()
        val p = player
        wasPlayingBeforePause = prepared && p?.isPlaying == true
        if (wasPlayingBeforePause) p?.pause()
        handler.removeCallbacks(progressTicker)
    }

    override fun onResume() {
        super.onResume()
        Ui.fullscreen(this)
        if (wasPlayingBeforePause && prepared) {
            player?.start()
            handler.post(progressTicker)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressTicker)
        releasePlayer()
        super.onDestroy()
    }

    private fun releasePlayer() {
        player?.let {
            runCatching { it.stop() }
            it.release()
        }
        player = null
        prepared = false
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
