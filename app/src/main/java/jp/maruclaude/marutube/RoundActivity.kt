package jp.maruclaude.marutube

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.abs

/**
 * 丸画面 (466x466想定): 音声検索ホーム + 検索結果カルーセル。
 * 文字とボタンは中央の安全域 (内接正方形 ≒ 一辺の71%) の内側に置く。
 */
class RoundActivity : Activity() {

    companion object {
        const val EXTRA_QUERY = "query"
        /** まるチャーム連携 (0.8): "video" / "music"。省略時は従来通り。 */
        const val EXTRA_MODE = "mode"
        /** まるチャーム連携 (0.8): trueなら検索結果の1件目をすぐ再生。 */
        const val EXTRA_AUTOPLAY = "autoplay"
        /** まるチャーム連携 (0.8): 呼び出し元 (診断用)。 */
        const val EXTRA_SOURCE = "source"
        private const val REQUEST_RECORD_AUDIO = 1001
    }

    private lateinit var container: FrameLayout
    private var speechRecognizer: SpeechRecognizer? = null
    private var carousel: CarouselView? = null
    private lateinit var volumeKeys: VolumeLongPress
    private var lastQuery: String = ""
    // 0.9.5: 丸画面ホームの再生中表示 (裏再生・メイン再生と連動)
    private var nowPlayingStrip: LinearLayout? = null
    private var nowPlayingTitle: TextView? = null
    private var nowPlayingToggle: Button? = null
    private val nowPlayingHandler = Handler(Looper.getMainLooper())
    private val nowPlayingListener: () -> Unit = { refreshNowPlayingStrip() }
    private val nowPlayingTicker = object : Runnable {
        override fun run() {
            refreshNowPlayingStrip()
            nowPlayingHandler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.currentScreen = "丸画面"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Ui.prepareWindow(this)
        volumeKeys = VolumeLongPress(
            this,
            onLongUp = {
                // カルーセル表示中は次の候補へ、ホームでは何もしない
                val c = carousel
                if (c != null && c.parent != null) {
                    DiagLog.log("round", "音量上長押しで次の候補")
                    c.moveBy(+1)
                } else {
                    DiagLog.log("round", "音量上長押し (カルーセル外のため無効)")
                }
            },
            onLongDown = {
                DiagLog.log("round", "音量下長押しでホームへ")
                carousel = null
                showHome()
            },
        )
        container = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        setContentView(container)
        Ui.fullscreen(this)
        // 実際にどのdisplay・サイズで開いたかを記録 (丸画面に映ったかの判定材料)
        DiagLog.log("round", "RoundActivity onCreate ${DiagLog.displayInfo(this)}")
        // 復元時は連携Intentを再実行しない (古い連携検索で勝手に
        // 再生しない、0.9.3)。新規の連携は onNewIntent か
        // savedInstanceState なしの onCreate で届く。
        if (savedInstanceState != null) {
            DiagLog.log("link", "復元のため連携検索は再実行しない")
            showHome()
        } else if (!handleLinkIntent(intent)) {
            showHome()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DiagLog.log("round", "RoundActivity onNewIntent ${DiagLog.displayInfo(this)}")
        handleLinkIntent(intent)
    }

    /**
     * まるチャーム連携 (0.8) の受け口。検索ワードがあれば検索し、
     * autoplay=trueなら1件目をすぐ再生する (mode=musicは音声のみ)。
     * ワードは200文字まで、modeは video/music 以外を無視する。
     * @return 検索を始めたらtrue (ホーム表示が不要)
     */
    private fun handleLinkIntent(intent: Intent?): Boolean {
        val query = intent?.getStringExtra(EXTRA_QUERY)?.trim()?.take(200)
        if (query.isNullOrBlank()) return false
        val mode = intent.getStringExtra(EXTRA_MODE)
            ?.takeIf { it == "video" || it == "music" }
        val autoplay = intent.getBooleanExtra(EXTRA_AUTOPLAY, false)
        val source = intent.getStringExtra(EXTRA_SOURCE)?.take(32)
        DiagLog.log("link", "連携検索 source=$source mode=$mode autoplay=$autoplay")
        doSearch(query, mode, autoplay)
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::volumeKeys.isInitialized && volumeKeys.dispatch(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        CrashLog.currentScreen = "丸画面"
        Ui.fullscreen(this)
        Ui.forceRoundWindow(this)
        DiagLog.log("round", "RoundActivity onResume ${DiagLog.displayInfo(this)}")
        PlayerActivity.addNowPlayingListener(nowPlayingListener)
        nowPlayingHandler.removeCallbacks(nowPlayingTicker)
        nowPlayingHandler.post(nowPlayingTicker)
        refreshNowPlayingStrip()
    }

    /** 丸画面ホームの再生中表示を更新する (0.9.5)。 */
    private fun refreshNowPlayingStrip() {
        val strip = nowPlayingStrip ?: return
        val snap = PlayerActivity.nowPlaying
        if (snap == null) {
            if (strip.visibility != View.GONE) {
                strip.visibility = View.GONE
                DiagLog.log("sync", "丸画面再生中表示を非表示 (再生なし)")
            }
            return
        }
        if (strip.visibility != View.VISIBLE) {
            strip.visibility = View.VISIBLE
            DiagLog.log(
                "sync",
                "丸画面再生中表示 ${snap.stateLabel} ownerDisplay=${snap.ownerDisplayId}"
            )
        }
        nowPlayingTitle?.text =
            "${snap.stateLabel}: ${snap.title.ifBlank { "(タイトル取得中)" }}"
        nowPlayingToggle?.text = if (snap.isPlaying || snap.playWhenReady) "⏸" else "▶"
    }

    /**
     * 丸画面の文字を一括で小さくする (0.9.5)。
     * 実機報告「文字が大きすぎて何が書いてあるか分からない」への対応で、
     * ボタン・見出し・本文を466x466で読める大きさへ寄せる。
     * メイン画面の文字には触らない。
     */
    private fun shrinkRoundText(root: View) {
        val scaledDensity = resources.displayMetrics.scaledDensity
        fun visit(view: View) {
            when (view) {
                is Button -> {
                    val isMic = view.text?.contains("音声検索") == true
                    view.textSize = if (isMic) 15f else 12f
                    if (!isMic) {
                        view.minHeight = Ui.dp(this, 40f)
                        view.setPadding(
                            Ui.dp(this, 4f), 0, Ui.dp(this, 4f), 0
                        )
                    }
                }
                is TextView -> {
                    val currentSp = view.textSize / scaledDensity
                    view.textSize = when {
                        currentSp >= 19f -> 17f
                        currentSp >= 17f -> 16f
                        currentSp > 13f -> 13f
                        else -> currentSp
                    }
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
        }
        visit(root)
    }

    override fun onPause() {
        DiagLog.log("round", "RoundActivity onPause")
        PlayerActivity.removeNowPlayingListener(nowPlayingListener)
        nowPlayingHandler.removeCallbacks(nowPlayingTicker)
        super.onPause()
    }

    override fun onDestroy() {
        DiagLog.log("round", "RoundActivity onDestroy")
        speechRecognizer?.destroy()
        speechRecognizer = null
        super.onDestroy()
    }

    /** 中央安全域に収まる縦レイアウトを返す。 */
    private fun safeColumn(): LinearLayout {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        // 内接正方形の余白 ≒ (1 - 1/√2)/2 ≒ 14.6%。少し緩めて12%。
        val margin = (resources.displayMetrics.widthPixels * 0.12f).toInt()
        params.setMargins(margin, margin, margin, margin)
        column.layoutParams = params
        return column
    }

    private fun showHome(message: String? = null) {
        carousel = null
        container.removeAllViews()
        val column = safeColumn()
        column.addView(Ui.label(this, "まるチューブ", 20f, bold = true).apply {
            gravity = Gravity.CENTER
        })
        if (message != null) {
            column.addView(Ui.selectable(Ui.label(this, message, 13f, Ui.MUTED)).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@RoundActivity, 6f), 0, 0)
            })
        }
        // 再生中表示 (0.9.5): 裏再生・メイン再生中でも丸画面ホームから
        // 状態が見えて、一時停止・停止・次曲・プレイヤーを開くことができる。
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = Ui.roundedBg(Ui.SURFACE, 14f, this@RoundActivity)
            setPadding(
                Ui.dp(this@RoundActivity, 10f), Ui.dp(this@RoundActivity, 6f),
                Ui.dp(this@RoundActivity, 10f), Ui.dp(this@RoundActivity, 6f),
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 10f) }
        }
        nowPlayingTitle = Ui.label(this, "", 12f, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        strip.addView(nowPlayingTitle)
        val stripButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@RoundActivity, 4f), 0, 0)
        }
        nowPlayingToggle = Ui.button(this, "⏸", accent = true).apply {
            contentDescription = "再生/一時停止"
            setOnClickListener { PlayerActivity.toggleFromBar("丸画面再生中表示") }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        }
        stripButtons.addView(nowPlayingToggle)
        stripButtons.addView(Ui.button(this, "⏹ 停止").apply {
            setOnClickListener { PlayerActivity.stopFromBar("丸画面再生中表示") }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        })
        stripButtons.addView(Ui.button(this, "⏭ 次").apply {
            setOnClickListener { PlayerActivity.nextFromBar("丸画面再生中表示") }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        })
        stripButtons.addView(Ui.button(this, "開く").apply {
            setOnClickListener {
                val intent = PlayerActivity.openNowPlayingIntent(this@RoundActivity)
                    ?: return@setOnClickListener
                DiagLog.log("sync", "丸画面再生中表示からプレイヤーを開く")
                val onRound = runCatching { display?.displayId }.getOrNull() ==
                    RoundLaunch.ROUND_DISPLAY_ID
                runCatching {
                    if (onRound) startActivity(intent, RoundLaunch.options().toBundle())
                    else startActivity(intent)
                }.onFailure { runCatching { startActivity(intent) } }
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        strip.addView(stripButtons)
        nowPlayingStrip = strip
        column.addView(strip)
        refreshNowPlayingStrip()
        val micSize = Ui.dp(this, if (PlayerActivity.nowPlaying != null) 80f else 104f)
        val mic = Button(this).apply {
            text = "🎤\n音声検索"
            textSize = 18f
            setTextColor(Ui.TEXT)
            background = Ui.circleBg(Ui.ACCENT)
            layoutParams = LinearLayout.LayoutParams(micSize, micSize).apply {
                topMargin = Ui.dp(this@RoundActivity, 18f)
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setOnClickListener { startVoiceSearch() }
        }
        column.addView(mic)
        val homeButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 14f) }
        }
        homeButtons.addView(Ui.button(this, "履歴").apply {
            setOnClickListener { showHistoryCarousel() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        })
        homeButtons.addView(Ui.button(this, "再生リスト").apply {
            setOnClickListener { showPlaylistPicker() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        column.addView(homeButtons)
        // 登録チャンネル / 新着まとめ (0.7)
        val channelButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
        }
        channelButtons.addView(Ui.button(this, "🔔 登録").apply {
            setOnClickListener { showChannelPicker() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        })
        channelButtons.addView(Ui.button(this, "🆕 新着").apply {
            setOnClickListener { showLatestCarousel() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        })
        // 全登録ミックス再生は補助入口 (0.9.4)。主役はチャンネル単位の再生。
        channelButtons.addView(Ui.button(this, "▶ 全部").apply {
            setOnClickListener { playAllChannelsCarousel() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        column.addView(channelButtons)
        // 音楽のみ検索の切替 (0.5.2)。音声検索にも効く。設定はメイン画面と共通。
        column.addView(Ui.button(this, "").apply {
            fun refresh() {
                text = "🎵 音楽のみ: " +
                    if (Store.musicSearchOnly(this@RoundActivity)) "ON" else "OFF"
            }
            refresh()
            setOnClickListener {
                Store.setMusicSearchOnly(
                    this@RoundActivity, !Store.musicSearchOnly(this@RoundActivity)
                )
                refresh()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
        })
        // まるチャーム連携 (0.8): 相手が入っている端末だけ「チャームに戻る」を出す
        if (CharmLink.isInstalled(this)) {
            column.addView(Ui.button(this, "チャームに戻る").apply {
                setOnClickListener { CharmLink.open(this@RoundActivity) }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
            })
        }
        column.addView(Ui.diagLine(this).apply {
            setPadding(0, Ui.dp(this@RoundActivity, 10f), 0, 0)
        })
        shrinkRoundText(column)
        container.addView(column)
        refreshNowPlayingStrip()
    }

    private fun showLoading(text: String) {
        carousel = null
        container.removeAllViews()
        val column = safeColumn()
        column.addView(ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        })
        column.addView(Ui.label(this, text, 15f).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@RoundActivity, 12f), 0, 0)
        })
        shrinkRoundText(column)
        container.addView(column)
    }

    private fun showError(
        text: String,
        operation: String = "丸画面",
        detail: String? = null,
        retry: () -> Unit,
    ) {
        container.removeAllViews()
        val column = safeColumn()
        column.addView(Ui.label(this, "うまくいきませんでした", 17f, bold = true).apply {
            gravity = Gravity.CENTER
        })
        column.addView(Ui.selectable(Ui.label(this, text, 13f, Ui.MUTED)).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@RoundActivity, 8f), 0, Ui.dp(this@RoundActivity, 10f))
        })
        val report = Ui.errorReport(this, operation, text, detail)
        column.addView(Ui.button(this, "エラーをコピー").apply {
            setOnClickListener { Ui.copyToClipboard(this@RoundActivity, "まるチューブ エラー", report) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = Ui.dp(this@RoundActivity, 8f) }
        })
        column.addView(Ui.button(this, "もう一度", accent = true).apply {
            setOnClickListener { retry() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })
        column.addView(Ui.button(this, "ホームへ").apply {
            setOnClickListener { showHome() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
        })
        shrinkRoundText(column)
        container.addView(column)
    }

    private fun doSearch(
        query: String,
        mode: String? = null,
        autoplay: Boolean = false,
    ) {
        lastQuery = query
        // 連携でmodeが明示されたらそれを優先し、無ければ従来の音楽のみ設定に従う
        val musicOnly = when (mode) {
            "music" -> true
            "video" -> false
            else -> Store.musicSearchOnly(this)
        }
        showLoading("検索中\n$query" + if (musicOnly) "\n(音楽のみ)" else "")
        YouTubeRepository.search(query, musicOnly) { items, error, _ ->
            if (isFinishing || isDestroyed) return@search
            if (error != null) {
                showError(error.summary, "音声/丸画面検索: $query", error.detail) {
                    doSearch(query, mode, autoplay)
                }
            } else {
                Store.addSearchHistory(this, query, musicOnly)
                val first = items.firstOrNull()
                if (autoplay && first != null) {
                    // まるチャーム連携 (0.8): 1件目をすぐ再生。
                    // musicは音声のみ再生の既存経路 (画質=AUDIO) を使う。
                    // 0.9.2: 再生前に検索結果カルーセルを用意しておく。
                    // 以前は「検索中」画面のままプレイヤーを開いていたため、
                    // 音量下長押しで一覧へ戻ると古い検索中画面が残って
                    // 動かなかった (実機報告)。戻り先の一覧を先に作る。
                    // カルーセルからのタップ再生も同じ音声のみ設定を引き継ぐ。
                    showCarousel(items, audioOnly = mode == "music")
                    DiagLog.log("link", "autoplay 1件目を再生 mode=$mode (戻り先カルーセル用意済み)")
                    playItem(
                        first, items, "検索結果", 0L,
                        audioOnly = mode == "music", route = "連携autoplay",
                    )
                } else {
                    if (autoplay) DiagLog.log("link", "autoplayだが検索結果が空")
                    showCarousel(items)
                }
            }
        }
    }

    private fun showHistoryCarousel() {
        val entries = Store.history(this)
        DiagLog.log("round", "履歴カルーセル ${entries.size}件")
        if (entries.isEmpty()) {
            showHome("履歴はまだありません")
            return
        }
        // 0.9.1: 続き位置は resumeFor に名前付きで渡す。トレーリングラムダだと
        // 最後の引数 onSelect に束縛され、タップしても再生に進まなかった (実機報告)。
        showCarousel(
            entries.map { it.item },
            queueName = "履歴",
            resumeFor = { item ->
                entries.firstOrNull { it.item.url == item.url }?.positionMs ?: 0L
            },
        )
    }

    private fun showPlaylistPicker() {
        val lists = Store.playlists(this)
        DiagLog.log("round", "再生リスト選択 ${lists.size}件")
        container.removeAllViews()
        carousel = null
        val column = safeColumn()
        column.addView(Ui.label(this, "再生リスト", 18f, bold = true).apply {
            gravity = Gravity.CENTER
        })
        // シャッフル/リピート切替 (0.6.1)。設定はメイン画面・プレイヤーと共通。
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
        }
        val shuffleButton = Ui.button(this, "")
        val repeatButton = Ui.button(this, "")
        fun refreshModeButtons() {
            shuffleButton.text = "🔀 " + if (Store.shuffle(this@RoundActivity)) "ON" else "OFF"
            repeatButton.text = "🔁 ${Store.repeatMode(this@RoundActivity).label}"
        }
        shuffleButton.setOnClickListener {
            val next = !Store.shuffle(this@RoundActivity)
            Store.setShuffle(this@RoundActivity, next)
            PlayQueue.resetShuffleHistory()
            TubeMediaSession.refreshModes(this@RoundActivity)
            DiagLog.log("round", "シャッフル切替 -> ${if (next) "ON" else "OFF"} (再生リスト選択)")
            refreshModeButtons()
        }
        repeatButton.setOnClickListener {
            val next = Store.repeatMode(this@RoundActivity).next()
            Store.setRepeatMode(this@RoundActivity, next)
            TubeMediaSession.refreshModes(this@RoundActivity)
            DiagLog.log("round", "リピート切替 -> ${next.label} (再生リスト選択)")
            refreshModeButtons()
        }
        refreshModeButtons()
        modeRow.addView(shuffleButton.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@RoundActivity, 6f) }
        })
        modeRow.addView(repeatButton.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        column.addView(modeRow)
        if (lists.isEmpty()) {
            column.addView(Ui.label(
                this, "リストはまだありません。メイン画面で作ってください", 13f, Ui.MUTED
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(this@RoundActivity, 10f), 0, 0)
            })
        }
        for (list in lists.take(4)) {
            column.addView(Ui.button(this, "${list.name} (${list.items.size})").apply {
                setOnClickListener {
                    if (list.items.isEmpty()) showHome("このリストは空です")
                    else showCarousel(list.items, queueName = list.name)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
            })
        }
        column.addView(Ui.button(this, "⌂ ホーム").apply {
            setOnClickListener { showHome() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 12f) }
        })
        shrinkRoundText(column)
        container.addView(column)
    }

    /**
     * カルーセル選択・連携autoplay共通の再生開始 (0.8で切り出し)。
     * audioOnly=trueなら音声のみ再生 (連携mode=music)。
     */
    private fun playItem(
        item: VideoItem,
        items: List<VideoItem>,
        queueName: String,
        resumeMs: Long,
        audioOnly: Boolean,
        route: String,
    ) {
        PlayQueue.set(queueName, items, items.indexOf(item).coerceAtLeast(0))
        val tapMs = android.os.SystemClock.elapsedRealtime()
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_URL, item.url)
            putExtra(PlayerActivity.EXTRA_TITLE, item.title)
            putExtra(PlayerActivity.EXTRA_THUMBNAIL, item.thumbnailUrl)
            putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
            if (audioOnly) putExtra(PlayerActivity.EXTRA_AUDIO_ONLY, true)
            putExtra(PlayerActivity.EXTRA_TAP_MS, tapMs)
            putExtra(PlayerActivity.EXTRA_LAUNCH_ROUTE, route)
            // タップ/連携は再生の意思表示。同じ動画が一時停止中でも
            // 引き継いで再生する (0.9.3、メイン画面とそろえた)
            putExtra(PlayerActivity.EXTRA_PLAY_ON_OPEN, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val onRound = runCatching { display?.displayId }.getOrNull() ==
            RoundLaunch.ROUND_DISPLAY_ID
        DiagLog.log("round", "カルーセルから再生 onRound=$onRound")
        // 同じ動画が再生中 (メイン画面・裏再生含む) なら継続して開く (0.6)
        if (PlayerActivity.hasContinuable(item.url)) {
            DiagLog.log("round", "再生中の動画を継続して丸画面で開く")
            intent.putExtra(PlayerActivity.EXTRA_CONTINUE, true)
            runCatching {
                if (onRound) startActivity(intent, RoundLaunch.options().toBundle())
                else startActivity(intent)
            }.onFailure {
                DiagLog.log("round", "継続起動失敗 ${it.javaClass.simpleName} -> 通常起動")
                runCatching { startActivity(intent) }
            }
            return
        }
        // 既存プレイヤー (別display含む) を終了させてから開く。
        // 残したまま開くとbounds崩れ・二重取得の原因になった (0.5実機)。
        PlayerActivity.finishExistingThen {
            runCatching {
                if (onRound) {
                    runCatching { startActivity(intent, RoundLaunch.options().toBundle()) }
                        .onFailure {
                            DiagLog.log("round", "プレイヤー丸画面起動失敗 ${it.javaClass.simpleName} -> 通常起動")
                            startActivity(intent)
                        }
                } else {
                    startActivity(intent)
                }
            }
        }
    }

    /**
     * 再生用カルーセル。タップで playItem へ進む。
     * 0.9.1: 選択専用と関数を分けた。以前は resumeFor と onSelect が
     * 同じ関数に並び、履歴の続き位置ラムダがトレーリングラムダとして
     * onSelect に誤束縛され、タップしても再生しなかった。
     */
    private fun showCarousel(
        items: List<VideoItem>,
        queueName: String = "検索結果",
        resumeFor: (VideoItem) -> Long = { 0L },
        // 0.9.2: 連携autoplay (mode=music) の戻り先では、カルーセルから
        // タップ再生しても音声のみのままにするため引き継げるようにした。
        audioOnly: Boolean = false,
    ) = showCarouselInternal(items, queueName, resumeFor, onSelect = null, audioOnly = audioOnly)

    /** 選択専用カルーセル (登録チャンネル等)。タップでは再生せず onSelect を呼ぶ。 */
    private fun showCarouselSelect(
        items: List<VideoItem>,
        queueName: String,
        onSelect: (VideoItem) -> Unit,
    ) = showCarouselInternal(
        items, queueName, resumeFor = { 0L }, onSelect = onSelect, audioOnly = false
    )

    private fun showCarouselInternal(
        items: List<VideoItem>,
        queueName: String,
        resumeFor: (VideoItem) -> Long,
        onSelect: ((VideoItem) -> Unit)?,
        audioOnly: Boolean,
    ) {
        container.removeAllViews()
        val carouselView = CarouselView(this, items) { item ->
            if (onSelect != null) {
                onSelect(item)
                return@CarouselView
            }
            playItem(
                item, items, queueName, resumeFor(item),
                audioOnly = audioOnly, route = "丸画面タップ",
            )
        }
        carousel = carouselView
        container.addView(
            carouselView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ),
        )
        // 左下 (安全域内) にホームへ戻る小ボタン
        val home = Ui.button(this, "⌂").apply {
            setOnClickListener { showHome() }
        }
        val size = Ui.dp(this, 52f)
        val margin = (resources.displayMetrics.widthPixels * 0.14f).toInt()
        container.addView(home, FrameLayout.LayoutParams(size, size).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(margin, 0, 0, margin)
        })
        // 右下に音声検索の小ボタン
        val mic = Ui.button(this, "🎤", accent = true).apply {
            setOnClickListener { startVoiceSearch() }
        }
        container.addView(mic, FrameLayout.LayoutParams(size, size).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(0, 0, margin, margin)
        })
    }

    /** 登録チャンネル選択 (0.7)。カルーセルで選び、タップで動画一覧へ。 */
    private fun showChannelPicker() {
        val channels = Store.channels(this)
        DiagLog.log("round", "登録チャンネル選択 ${channels.size}件")
        if (channels.isEmpty()) {
            showHome("登録チャンネルはまだありません")
            return
        }
        val items = channels.map {
            VideoItem(it.url, it.name, "登録チャンネル", -1, it.avatarUrl)
        }
        showCarouselSelect(items, queueName = "登録チャンネル") { item ->
            val channel = channels.firstOrNull { it.url == item.url } ?: return@showCarouselSelect
            showChannelActions(channel)
        }
    }

    private fun showChannelVideosCarousel(channel: ChannelSub) {
        showLoading("${channel.name}\nの動画を読み込み中…")
        YouTubeRepository.channelVideos(channel.url) { name, avatar, videos, error, _ ->
            if (isFinishing || isDestroyed) return@channelVideos
            if (error != null) {
                showError(error.summary, "チャンネル動画: ${channel.name}", error.detail) {
                    showChannelVideosCarousel(channel)
                }
            } else {
                if (!name.isNullOrBlank()) {
                    Store.refreshChannelInfo(this, channel.url, name, avatar)
                }
                if (videos.isEmpty()) showHome("動画がありませんでした")
                else showCarousel(videos, queueName = name ?: channel.name)
            }
        }
    }

    /** 登録チャンネルの新着まとめ (0.7)。 */
    private fun showLatestCarousel() {
        val channels = Store.channels(this)
        DiagLog.log("round", "新着まとめ ${channels.size}チャンネル")
        if (channels.isEmpty()) {
            showHome("登録チャンネルはまだありません")
            return
        }
        showLoading("新着を集めています…")
        YouTubeRepository.latestFromChannels(channels) { items, error, _ ->
            if (isFinishing || isDestroyed) return@latestFromChannels
            if (error != null) {
                showError(error.summary, "新着まとめ", error.detail) { showLatestCarousel() }
            } else if (items.isEmpty()) {
                showHome("新着がありませんでした")
            } else {
                showCarousel(items, queueName = "新着まとめ")
            }
        }
    }

    /**
     * 登録チャンネルの操作選択 (0.9.4)。主役は「このチャンネルを再生」で、
     * 選んだチャンネルの動画/曲をそのまま続けて流す。
     */
    private fun showChannelActions(channel: ChannelSub) {
        carousel = null
        container.removeAllViews()
        val column = safeColumn()
        column.addView(Ui.label(this, channel.name, 18f, bold = true).apply {
            gravity = Gravity.CENTER
        })
        column.addView(Ui.button(this, "▶ このチャンネルを再生", accent = true).apply {
            setOnClickListener { playChannelCarousel(channel) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 16f) }
        })
        column.addView(Ui.button(this, "動画一覧").apply {
            setOnClickListener { showChannelVideosCarousel(channel) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
        })
        column.addView(Ui.button(this, "⌂ ホーム").apply {
            setOnClickListener { showHome() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@RoundActivity, 8f) }
        })
        shrinkRoundText(column)
        container.addView(column)
    }

    /** 選んだチャンネルを取得してすぐ再生し、戻り先カルーセルも用意する。 */
    private fun playChannelCarousel(channel: ChannelSub) {
        showLoading("${channel.name}\nの動画を読み込み中…")
        DiagLog.log("round", "チャンネル再生開始 ${channel.name}")
        YouTubeRepository.channelVideos(channel.url) { name, avatar, videos, error, _ ->
            if (isFinishing || isDestroyed) return@channelVideos
            if (error != null || videos.isEmpty()) {
                showError(
                    error?.summary ?: "動画が見つかりませんでした",
                    "チャンネル再生: ${channel.name}",
                    error?.detail ?: "",
                ) { playChannelCarousel(channel) }
            } else {
                if (!name.isNullOrBlank()) {
                    Store.refreshChannelInfo(this, channel.url, name, avatar)
                }
                val queueName = name ?: channel.name
                showCarousel(videos, queueName = queueName)
                startQueuePlayback(videos, queueName)
            }
        }
    }

    /** 登録チャンネル全般をまとめて再生する補助入口 (0.9.4)。 */
    private fun playAllChannelsCarousel() {
        val channels = Store.channels(this)
        DiagLog.log("round", "登録チャンネル全般再生 ${channels.size}チャンネル")
        if (channels.isEmpty()) {
            showHome("登録チャンネルはまだありません")
            return
        }
        showLoading("登録チャンネルの動画を集めています…")
        YouTubeRepository.allChannelVideos(channels) { items, error, okChannels ->
            if (isFinishing || isDestroyed) return@allChannelVideos
            if (error != null || items.isEmpty()) {
                showError(
                    error?.summary ?: "動画を取得できませんでした",
                    "登録チャンネル全般再生",
                    error?.detail ?: "",
                ) { playAllChannelsCarousel() }
            } else {
                DiagLog.log(
                    "round",
                    "登録チャンネル全般 ${items.size}件 " +
                        "(成功${okChannels}/${channels.size}チャンネル)"
                )
                showCarousel(items, queueName = "登録チャンネル全般")
                startQueuePlayback(items, "登録チャンネル全般")
            }
        }
    }

    /** キュー再生開始。シャッフルONなら開始曲もランダムに選ぶ。 */
    private fun startQueuePlayback(videos: List<VideoItem>, queueName: String) {
        if (videos.isEmpty()) return
        val startIndex = if (Store.shuffle(this)) videos.indices.random() else 0
        DiagLog.log(
            "round",
            "キュー再生開始 name=$queueName 件数=${videos.size} 開始index=$startIndex " +
                "シャッフル=${if (Store.shuffle(this)) "ON" else "OFF"}"
        )
        playItem(
            videos[startIndex], videos, queueName,
            resumeMs = 0L, audioOnly = false, route = "登録チャンネル再生",
        )
    }

    private fun startVoiceSearch() {
        DiagLog.log("round", "音声検索開始")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showError("この端末では音声認識が使えません", "音声検索") { showHome() }
            return
        }
        speechRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = showLoading("聞いています…\n話してください")
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = showLoading("認識中…")
            override fun onError(error: Int) {
                val text = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "聞き取れませんでした"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "声が聞こえませんでした"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "マイクの許可が必要です"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "音声認識の通信に失敗しました"
                    else -> "音声認識エラー (コード $error)"
                }
                showError(text, "音声検索") { startVoiceSearch() }
            }

            override fun onResults(results: Bundle?) {
                val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val query = texts?.firstOrNull()?.trim()
                if (query.isNullOrEmpty()) {
                    showError("聞き取れませんでした", "音声検索") { startVoiceSearch() }
                } else {
                    doSearch(query)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ja-JP")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        recognizer.startListening(intent)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startVoiceSearch()
            } else {
                showError("マイクの許可がないと音声検索できません", "音声検索(マイク許可)") { startVoiceSearch() }
            }
        }
    }
}

/**
 * 検索結果カルーセル: 中央に1件大きく、上下に前後の候補を小さく半透明で表示。
 * 上下フリック/ドラッグで送り、中央タップで再生。
 */
class CarouselView(
    context: android.content.Context,
    private val items: List<VideoItem>,
    private val onPlay: (VideoItem) -> Unit,
) : View(context) {

    private var index = 0
    private val bitmaps = mutableMapOf<String, Bitmap>()
    private val loading = mutableSetOf<String>()

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 0, 0, 0) }
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.SURFACE }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.TEXT
        // 0.9.5: 丸画面で大きすぎて読めない報告を受けて縮小
        textSize = Ui.dp(context, 13.5f).toFloat()
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.MUTED
        textSize = Ui.dp(context, 11f).toFloat()
    }
    private val countPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.MUTED
        textSize = Ui.dp(context, 10f).toFloat()
        textAlign = Paint.Align.CENTER
    }

    init {
        setBackgroundColor(Ui.BG)
        preloadAround()
    }

    private fun preloadAround() {
        for (i in index - 1..index + 1) {
            val item = items.getOrNull(i) ?: continue
            val url = item.thumbnailUrl ?: continue
            if (bitmaps.containsKey(url) || loading.contains(url)) continue
            loading.add(url)
            ThumbLoader.load(url) { bitmap ->
                loading.remove(url)
                if (bitmap != null) {
                    bitmaps[url] = bitmap
                    invalidate()
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val safe = minOf(w, h) * 0.707f // 内接正方形の一辺

        // 前後の候補 (小さく、上下の三日月寄り)
        drawSideItem(canvas, items.getOrNull(index - 1), cx, h * 0.10f, safe * 0.34f)
        drawSideItem(canvas, items.getOrNull(index + 1), cx, h * 0.90f, safe * 0.34f)

        val item = items.getOrNull(index) ?: return
        // 中央サムネイル (円形マスク)
        val thumbR = safe * 0.34f
        val thumbCy = h * 0.38f
        drawCircularThumb(canvas, item, cx, thumbCy, thumbR)

        // タイトル (最大2行、安全域幅)
        val textWidth = (safe * 0.92f).toInt()
        val titleLayout = StaticLayout.Builder
            .obtain(item.title, 0, item.title.length, titlePaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate(cx - textWidth / 2f, thumbCy + thumbR + Ui.dp(context, 10f))
        titleLayout.draw(canvas)
        canvas.restore()

        val meta = buildString {
            append(item.uploader)
            append("  ")
            append(if (item.isLive) "LIVE" else formatDuration(item.durationSec))
            if (item.isShort) append("  Shorts")
        }
        metaPaint.textAlign = Paint.Align.CENTER
        val metaText = if (meta.length > 30) meta.take(29) + "…" else meta
        canvas.drawText(
            metaText, cx,
            thumbCy + thumbR + Ui.dp(context, 10f) + titleLayout.height + Ui.dp(context, 18f),
            metaPaint,
        )
        canvas.drawText("${index + 1} / ${items.size}", cx, h * 0.965f, countPaint)
    }

    private fun drawSideItem(canvas: Canvas, item: VideoItem?, cx: Float, cy: Float, diameter: Float) {
        if (item == null) return
        val r = diameter / 2f
        drawCircularThumb(canvas, item, cx, cy, r)
        canvas.drawCircle(cx, cy, r, dimPaint)
    }

    private fun drawCircularThumb(canvas: Canvas, item: VideoItem, cx: Float, cy: Float, r: Float) {
        val bitmap = item.thumbnailUrl?.let { bitmaps[it] }
        if (bitmap == null) {
            canvas.drawCircle(cx, cy, r, placeholderPaint)
            return
        }
        val path = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(path)
        // 中央を正方形に切り取って円に収める (centerCrop)
        val side = minOf(bitmap.width, bitmap.height)
        val srcLeft = (bitmap.width - side) / 2
        val srcTop = (bitmap.height - side) / 2
        val src = android.graphics.Rect(srcLeft, srcTop, srcLeft + side, srcTop + side)
        val dst = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawBitmap(bitmap, src, dst, thumbPaint)
        canvas.restore()
    }

    private var downY = 0f
    private var downX = 0f
    private var downTime = 0L

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                downX = event.x
                downTime = event.eventTime
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dy = event.y - downY
                val dx = event.x - downX
                val dt = (event.eventTime - downTime).coerceAtLeast(1)
                val velocityY = dy / dt * 1000f // px/sec
                val threshold = height * 0.12f
                val tapSlop = Ui.dp(context, 24f).toFloat()
                // 0.9.1: 移動量が小さい場合は速度によらずタップ扱い。
                // 短い接触のタップでも微小な動きで速度が600px/secを超え、
                // フリック誤判定で「反応なし」に見えることがあった (実機報告)。
                // フリックはタップ許容量を超えて動いた場合のみ速度条件も見る。
                when {
                    abs(dx) < tapSlop && abs(dy) < tapSlop -> {
                        // タップ: 上部=前へ、下部=次へ、中央=再生
                        when {
                            event.y < height * 0.20f -> {
                                DiagLog.log("round", "カルーセルタップ 前 index=$index")
                                move(-1)
                            }
                            event.y > height * 0.80f -> {
                                DiagLog.log("round", "カルーセルタップ 次 index=$index")
                                move(+1)
                            }
                            else -> {
                                DiagLog.log("round", "カルーセルタップ 再生 index=$index")
                                items.getOrNull(index)?.let(onPlay)
                            }
                        }
                    }
                    dy < -threshold || (dy < -tapSlop && velocityY < -600f) -> {
                        DiagLog.log("round", "カルーセルフリック 次 index=$index")
                        move(+1)
                    }
                    dy > threshold || (dy > tapSlop && velocityY > 600f) -> {
                        DiagLog.log("round", "カルーセルフリック 前 index=$index")
                        move(-1)
                    }
                    else -> DiagLog.log("round", "カルーセル判定なし index=$index")
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun moveBy(delta: Int) = move(delta)

    private fun move(delta: Int) {
        val next = (index + delta).coerceIn(0, items.lastIndex)
        if (next != index) {
            index = next
            preloadAround()
            invalidate()
        }
    }
}
