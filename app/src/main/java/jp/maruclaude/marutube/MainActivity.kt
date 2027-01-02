package jp.maruclaude.marutube

import android.app.Activity
import android.app.AlertDialog
import android.hardware.display.DisplayManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** メイン画面 (開いたとき): 検索・URL・結果リスト・丸画面起動。 */
class MainActivity : Activity() {

    private lateinit var searchInput: EditText
    private lateinit var urlInput: EditText
    private lateinit var status: TextView
    private lateinit var copyErrorButton: android.widget.Button
    private var lastErrorReport: String? = null
    private lateinit var progress: ProgressBar
    private lateinit var listView: ListView
    private var items: MutableList<VideoItem> = mutableListOf()
    private var lastQuery: String = ""
    // 0.6: 検索の追加読み込み
    private var lastMusicOnly: Boolean = false
    private var searchHasNext: Boolean = false
    private var loadingMore: Boolean = false
    private lateinit var resultAdapter: ResultAdapter
    private lateinit var loadMoreButton: android.widget.Button
    private lateinit var settingsSection: LinearLayout

    // 0.5: リスト表示モード (0.7で登録チャンネル/チャンネル動画/新着/検索履歴を追加)
    private enum class Mode {
        SEARCH, HISTORY, PLAYLISTS, PLAYLIST_ITEMS,
        CHANNELS, CHANNEL_VIDEOS, LATEST, ALL_CHANNELS, SEARCH_HISTORY,
    }
    private var mode = Mode.SEARCH
    private var historyEntries: List<HistoryEntry> = emptyList()
    private var playlists: List<Playlist> = emptyList()
    private var currentPlaylist: Playlist? = null
    private lateinit var qualityLabel: TextView
    private var notifButton: android.widget.Button? = null
    // 0.6.1: 再生リスト画面のシャッフル/リピート切替
    private var playlistModeRow: LinearLayout? = null
    private var shuffleButton: android.widget.Button? = null
    private var repeatButton: android.widget.Button? = null
    // 0.7: 登録チャンネル/検索履歴
    private var channelSubs: List<ChannelSub> = emptyList()
    private var currentChannel: ChannelSub? = null
    private var channelHasNext: Boolean = false
    private var searchHistoryEntries: List<SearchHistoryEntry> = emptyList()
    private var musicSearchButtonRef: android.widget.Button? = null
    private var latestButton: android.widget.Button? = null
    private var allChannelsButton: android.widget.Button? = null
    private var playChannelButton: android.widget.Button? = null
    // 0.9.5: 再生中バー (丸画面・裏再生と連動)
    private var nowPlayingBar: LinearLayout? = null
    private var nowPlayingTitle: TextView? = null
    private var nowPlayingState: TextView? = null
    private var nowPlayingToggle: android.widget.Button? = null
    private val nowPlayingHandler = Handler(Looper.getMainLooper())
    private val nowPlayingListener: () -> Unit = { refreshNowPlayingBar() }
    private val nowPlayingTicker = object : Runnable {
        override fun run() {
            refreshNowPlayingBar()
            nowPlayingHandler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.currentScreen = "メイン画面"
        setContentView(buildLayout())
        DiagLog.log("main", "onCreate ${DiagLog.displayInfo(this)}")
        // 復元時は共有/リンクIntentを再実行しない (勝手に再生しない、0.9.3)
        if (savedInstanceState == null) {
            handleIntent(intent)
        } else {
            DiagLog.log("main", "復元のため共有/リンクIntentは再実行しない")
        }
    }

    override fun onResume() {
        super.onResume()
        PlayerActivity.addNowPlayingListener(nowPlayingListener)
        nowPlayingHandler.removeCallbacks(nowPlayingTicker)
        nowPlayingHandler.post(nowPlayingTicker)
        refreshNowPlayingBar()
        CrashLog.currentScreen = "メイン画面"
        DiagLog.log("main", "onResume ${DiagLog.displayInfo(this)}")
        if (::qualityLabel.isInitialized) updateQualityLabel()
        refreshNotificationButton()
        refreshPlaylistModeButtons()
        when (mode) {
            Mode.HISTORY -> showHistory()
            Mode.PLAYLISTS -> showPlaylists()
            Mode.PLAYLIST_ITEMS -> currentPlaylist?.let { showPlaylistItems(it.id) }
            Mode.CHANNELS -> showChannels()
            Mode.SEARCH_HISTORY -> showSearchHistory()
            Mode.SEARCH, Mode.CHANNEL_VIDEOS, Mode.LATEST, Mode.ALL_CHANNELS -> {}
        }
    }

    override fun onPause() {
        DiagLog.log("main", "onPause")
        PlayerActivity.removeNowPlayingListener(nowPlayingListener)
        nowPlayingHandler.removeCallbacks(nowPlayingTicker)
        super.onPause()
    }

    /**
     * 再生中バーの表示更新 (0.9.5)。丸画面・裏再生の状態をそのまま出し、
     * メイン画面から一時停止・停止・次曲・プレイヤーを開くことができる。
     * ボタンを押さなくても onResume と状態変化で自動で追随する。
     */
    private fun refreshNowPlayingBar() {
        val bar = nowPlayingBar ?: return
        val snap = PlayerActivity.nowPlaying
        if (snap == null) {
            if (bar.visibility != View.GONE) {
                bar.visibility = View.GONE
                DiagLog.log("sync", "メイン再生中バー非表示 (再生なし)")
            }
            return
        }
        if (bar.visibility != View.VISIBLE) {
            bar.visibility = View.VISIBLE
            DiagLog.log(
                "sync",
                "メイン再生中バー表示 ${snap.stateLabel} ownerDisplay=${snap.ownerDisplayId}"
            )
        }
        nowPlayingTitle?.text = snap.title.ifBlank { "(タイトル取得中)" }
        val pos = formatDuration(snap.positionMs / 1000)
        val dur = if (snap.durationMs > 0) formatDuration(snap.durationMs / 1000) else "--:--"
        nowPlayingState?.text = buildString {
            append(snap.stateLabel)
            if (snap.uploader.isNotBlank()) append(" ・ ").append(snap.uploader)
            append(" ・ ").append(pos).append(" / ").append(dur)
            if (snap.audioOnly) append(" ・ 音声のみ")
        }
        nowPlayingToggle?.text = if (snap.isPlaying || snap.playWhenReady) "⏸" else "▶"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun buildLayout(): View {
        // 0.6: 検索結果リストを大きく取るため、設定・URL・診断類は
        // 折りたたみセクションへ寄せ、常時表示は検索と結果に絞る。
        val pad = Ui.dp(this, 12f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(pad, pad, pad, 0)
        }

        // ヘッダー: タイトル + 診断コピー (常時表示)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(Ui.label(this, "まるチューブ", 20f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(Ui.button(this, "診断をコピー").apply {
            setOnClickListener {
                DiagLog.log("main", "診断をコピー")
                Ui.copyToClipboard(this@MainActivity, "まるチューブ 診断報告", DiagLog.report(this@MainActivity))
                setStatus("診断をコピーしました。貼って送ってください")
            }
        })
        root.addView(headerRow)

        // 前回クラッシュ記録があれば最上部に表示 (コピー・消去可能)
        CrashLog.read(this)?.let { crashText ->
            val crashSection = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.roundedBg(Color.rgb(60, 24, 24), 12f, this@MainActivity)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
            }
            crashSection.addView(Ui.label(this, "前回クラッシュしました", 15f, bold = true))
            val crashLabel = Ui.selectable(Ui.label(this, crashText, 11f, Ui.MUTED))
            crashSection.addView(ScrollView(this).apply {
                addView(crashLabel)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 120f)
                ).apply {
                    topMargin = Ui.dp(this@MainActivity, 6f)
                    bottomMargin = Ui.dp(this@MainActivity, 8f)
                }
            })
            val crashButtons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            crashButtons.addView(Ui.button(this, "クラッシュ内容をコピー", accent = true).apply {
                setOnClickListener {
                    Ui.copyToClipboard(this@MainActivity, "まるチューブ クラッシュ記録", crashText)
                }
            })
            crashButtons.addView(Ui.button(this, "消去").apply {
                setOnClickListener {
                    CrashLog.clear(this@MainActivity)
                    crashSection.visibility = View.GONE
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = Ui.dp(this@MainActivity, 8f) }
            })
            crashSection.addView(crashButtons)
            root.addView(crashSection)
        }

        // 検索行
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
        }
        searchInput = EditText(this).apply {
            hint = "キーワードで検索"
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.MUTED)
            background = Ui.roundedBg(Ui.SURFACE, 12f, this@MainActivity)
            setPadding(pad, Ui.dp(this@MainActivity, 10f), pad, Ui.dp(this@MainActivity, 10f))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    doSearch()
                    true
                } else false
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchButton = Ui.button(this, "検索", accent = true).apply {
            setOnClickListener { doSearch() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = Ui.dp(this@MainActivity, 8f) }
        }
        searchRow.addView(searchInput)
        searchRow.addView(searchButton)
        // 検索履歴 (0.7)
        searchRow.addView(Ui.button(this, "🕘").apply {
            contentDescription = "検索履歴"
            setOnClickListener { showSearchHistory() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = Ui.dp(this@MainActivity, 6f) }
        })
        root.addView(searchRow)

        // 音楽のみ検索 + 丸画面 (横並びでコンパクトに)
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
        }
        val musicSearchButton = Ui.button(this, "").apply {
            musicSearchButtonRef = this
            fun refresh() {
                text = "🎵 音楽のみ: " +
                    if (Store.musicSearchOnly(this@MainActivity)) "ON" else "OFF"
            }
            refresh()
            setOnClickListener {
                val next = !Store.musicSearchOnly(this@MainActivity)
                Store.setMusicSearchOnly(this@MainActivity, next)
                refresh()
                setStatus(
                    if (next) "音楽のみ検索ON: YouTube Musicの曲だけが並びます"
                    else "音楽のみ検索OFF: 通常の動画検索です"
                )
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        }
        actionRow.addView(musicSearchButton)
        actionRow.addView(Ui.button(this, "● 丸画面で開く", accent = true).apply {
            setOnClickListener { openRound() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(actionRow)

        // 表示切替: 検索結果 / 履歴・続きから / 再生リスト
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
        }
        fun modeButton(text: String, action: () -> Unit) = Ui.button(this, text).apply {
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        }
        modeRow.addView(modeButton("検索結果") { showSearchResults() })
        modeRow.addView(modeButton("履歴・続きから") { showHistory() })
        modeRow.addView(modeButton("再生リスト") { showPlaylists() })
        modeRow.addView(modeButton("登録") { showChannels() })
        root.addView(modeRow)

        // 新着まとめ / 登録チャンネル全般再生 (0.7、0.9.4)。
        // 登録チャンネル表示中だけ出す。主役は各チャンネルの再生で、
        // 全登録ミックスは補助の入口として並べる。
        val channelActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
        }
        latestButton = Ui.button(this, "🆕 新着まとめ", accent = true).apply {
            visibility = View.GONE
            setOnClickListener { showLatest() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        }
        allChannelsButton = Ui.button(this, "▶ 登録を全部再生", accent = true).apply {
            visibility = View.GONE
            setOnClickListener { playAllChannels() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        channelActionRow.addView(latestButton)
        channelActionRow.addView(allChannelsButton)
        root.addView(channelActionRow)

        // チャンネル動画一覧から、そのチャンネルを続けて再生する (0.9.4)。
        playChannelButton = Ui.button(this, "▶ このチャンネルを再生", accent = true).apply {
            visibility = View.GONE
            setOnClickListener { playCurrentChannel() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        root.addView(playChannelButton)

        // 設定の折りたたみ (0.6): URL・画質・音声継続・通知・診断表示はここ
        val settingsToggle = Ui.button(this, "⚙ 設定").apply {
            setOnClickListener {
                val show = settingsSection.visibility != View.VISIBLE
                settingsSection.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "⚙ 設定を閉じる" else "⚙ 設定"
                DiagLog.log("main", "設定セクション ${if (show) "開く" else "閉じる"}")
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        root.addView(settingsToggle)

        settingsSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        settingsSection.addView(
            Ui.selectable(Ui.label(this, Ui.diagnostics(this), 11f, Ui.MUTED)).apply {
                setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
            }
        )
        // URL行
        val urlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
        }
        urlInput = EditText(this).apply {
            hint = "YouTubeのURL/プレイリストURLを貼り付け"
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.MUTED)
            background = Ui.roundedBg(Ui.SURFACE, 12f, this@MainActivity)
            setPadding(pad, Ui.dp(this@MainActivity, 10f), pad, Ui.dp(this@MainActivity, 10f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val playUrlButton = Ui.button(this, "再生").apply {
            setOnClickListener {
                val text = urlInput.text.toString()
                val playlistUrl = extractPlaylistUrl(text)
                val url = extractYoutubeUrl(text)
                when {
                    playlistUrl != null -> importPlaylist(playlistUrl)
                    url != null -> {
                        PlayQueue.clear()
                        openPlayer(url, null, null)
                    }
                    else -> setError("URL再生", "YouTubeのURLとして読み取れませんでした")
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = Ui.dp(this@MainActivity, 8f) }
        }
        urlRow.addView(urlInput)
        urlRow.addView(playUrlButton)
        settingsSection.addView(urlRow)

        // 画質設定 (720/480/360/音声のみ)
        val qualityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@MainActivity, 10f), 0, 0)
        }
        qualityLabel = Ui.label(this, "", 14f, bold = true)
        qualityRow.addView(qualityLabel)
        for (q in Quality.entries) {
            qualityRow.addView(Ui.button(this, q.label).apply {
                setOnClickListener {
                    Store.setQuality(this@MainActivity, q)
                    updateQualityLabel()
                    setStatus("画質設定: ${q.label}" +
                        if (q == Quality.AUDIO) " (Musicモード: 音声のみ再生)" else "")
                    if (q == Quality.AUDIO) requestNotificationPermission()
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = Ui.dp(this@MainActivity, 6f) }
            })
        }
        settingsSection.addView(qualityRow)
        updateQualityLabel()

        // 画面OFFでも音声継続 (0.5.1、既定ON)
        val bgAudioButton = Ui.button(this, "").apply {
            fun refresh() {
                text = "画面OFFでも音声継続: " +
                    if (Store.backgroundAudio(this@MainActivity)) "ON" else "OFF"
            }
            refresh()
            setOnClickListener {
                val next = !Store.backgroundAudio(this@MainActivity)
                Store.setBackgroundAudio(this@MainActivity, next)
                refresh()
                setStatus(
                    if (next) "画面OFF/閉じても音声だけ続けます (電池消費は増えます)"
                    else "画面OFF/閉じたら再生を止めます"
                )
                if (next) requestNotificationPermission()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        settingsSection.addView(bgAudioButton)

        // 通知許可の導線 (0.5.2): 許可が無いときだけ出す。
        notifButton = Ui.button(this, "通知を許可する (裏再生の通知・停止ボタン用)").apply {
            setOnClickListener {
                DiagLog.log("main", "通知許可ボタン")
                requestNotificationPermission()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        settingsSection.addView(notifButton)
        refreshNotificationButton()
        root.addView(settingsSection)

        // シャッフル/リピート切替 (0.6.1)。再生リスト表示中だけ出す。
        playlistModeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, Ui.dp(this@MainActivity, 8f), 0, 0)
        }
        shuffleButton = Ui.button(this, "").apply {
            setOnClickListener {
                val next = !Store.shuffle(this@MainActivity)
                Store.setShuffle(this@MainActivity, next)
                PlayQueue.resetShuffleHistory()
                refreshPlaylistModeButtons()
                TubeMediaSession.refreshModes(this@MainActivity)
                DiagLog.log("main", "シャッフル切替 -> ${if (next) "ON" else "OFF"} (再生リスト画面)")
                setStatus(if (next) "シャッフル再生ON: ランダムな順で再生します" else "順番再生に戻しました")
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        }
        repeatButton = Ui.button(this, "").apply {
            setOnClickListener {
                val next = Store.repeatMode(this@MainActivity).next()
                Store.setRepeatMode(this@MainActivity, next)
                refreshPlaylistModeButtons()
                TubeMediaSession.refreshModes(this@MainActivity)
                DiagLog.log("main", "リピート切替 -> ${next.label} (再生リスト画面)")
                setStatus("リピート: ${next.label}")
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        playlistModeRow?.addView(shuffleButton)
        playlistModeRow?.addView(repeatButton)
        root.addView(playlistModeRow)
        refreshPlaylistModeButtons()

        progress = ProgressBar(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = Ui.dp(this@MainActivity, 6f)
            }
        }
        root.addView(progress)

        status = Ui.selectable(Ui.label(this, "", 13f, Ui.MUTED)).apply {
            setPadding(0, Ui.dp(this@MainActivity, 6f), 0, Ui.dp(this@MainActivity, 4f))
        }
        root.addView(status)
        copyErrorButton = Ui.button(this, "エラーをコピー").apply {
            visibility = View.GONE
            setOnClickListener {
                lastErrorReport?.let { Ui.copyToClipboard(this@MainActivity, "まるチューブ エラー", it) }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = Ui.dp(this@MainActivity, 8f) }
        }
        root.addView(copyErrorButton)

        // 結果リスト (残り全部を使う、0.6)
        resultAdapter = ResultAdapter()
        loadMoreButton = Ui.button(this, "もっと見る").apply {
            visibility = View.GONE
            setOnClickListener { loadMoreResults("もっと見るボタン") }
        }
        listView = ListView(this).apply {
            divider = null
            setBackgroundColor(Ui.BG)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addFooterView(loadMoreButton)
            adapter = resultAdapter
            setOnItemClickListener { _, _, position, _ -> onListItemClick(position) }
            setOnItemLongClickListener { _, _, position, _ ->
                onListItemLongClick(position)
                true
            }
            // 末尾近くまでスクロールしたら自動で追加読み込み (0.6)
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
                override fun onScroll(
                    view: AbsListView?, firstVisibleItem: Int,
                    visibleItemCount: Int, totalItemCount: Int,
                ) {
                    if (((mode == Mode.SEARCH && searchHasNext) ||
                            (mode == Mode.CHANNEL_VIDEOS && channelHasNext)) && !loadingMore &&
                        totalItemCount > 0 &&
                        firstVisibleItem + visibleItemCount >= totalItemCount - 5
                    ) {
                        loadMoreResults("スクロール")
                    }
                }
            })
        }
        root.addView(listView)

        // 再生中バー (0.9.5): 丸画面・裏再生と連動し、ここから止められる。
        // 以前は丸画面で再生中にメインを開いても再生中表示が無く、
        // 止めるにはプレイヤーを開き直す必要があった。
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = Ui.roundedBg(Ui.SURFACE, 14f, this@MainActivity)
            setPadding(pad, Ui.dp(this@MainActivity, 8f), pad, Ui.dp(this@MainActivity, 8f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = Ui.dp(this@MainActivity, 8f)
                bottomMargin = Ui.dp(this@MainActivity, 10f)
            }
        }
        nowPlayingTitle = Ui.label(this, "", 14f, bold = true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        bar.addView(nowPlayingTitle)
        nowPlayingState = Ui.label(this, "", 12f, Ui.MUTED).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        bar.addView(nowPlayingState)
        val barButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(this@MainActivity, 6f), 0, 0)
        }
        nowPlayingToggle = Ui.button(this, "⏸", accent = true).apply {
            contentDescription = "再生/一時停止"
            setOnClickListener { PlayerActivity.toggleFromBar("メイン再生中バー") }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        }
        barButtons.addView(nowPlayingToggle)
        barButtons.addView(Ui.button(this, "⏹ 停止").apply {
            setOnClickListener { PlayerActivity.stopFromBar("メイン再生中バー") }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        })
        barButtons.addView(Ui.button(this, "⏭ 次").apply {
            setOnClickListener { PlayerActivity.nextFromBar("メイン再生中バー") }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = Ui.dp(this@MainActivity, 6f) }
        })
        barButtons.addView(Ui.button(this, "開く").apply {
            setOnClickListener {
                // 0.9.7: 明示タップとして移行準備をして開く。再生中なら
                // 再生が続き、一時停止中なら止まったまま開く。
                if (!PlayerActivity.shouldAcceptOpen()) return@setOnClickListener
                val intent = PlayerActivity.openNowPlayingIntent(
                    this@MainActivity, explicitOpen = true, source = "メイン再生中バー",
                    targetDisplayId = 0,
                ) ?: return@setOnClickListener
                setStatus("再生を開いています…")
                runCatching {
                    val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(0)
                    startActivity(intent, options.toBundle())
                }.onFailure {
                    DiagLog.log("main", "再生中バーから開く失敗 ${it.javaClass.simpleName} -> 通常起動")
                    runCatching { startActivity(intent) }
                }
                // 0.9.8: 既存タスクが裏に残らないよう前面へ寄せる
                window.decorView.postDelayed({
                    PlayerActivity.bringPlayerTaskToFront(this@MainActivity)
                }, 350)
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        bar.addView(barButtons)
        nowPlayingBar = bar
        root.addView(bar)
        refreshNowPlayingBar()
        return root
    }

    private fun doSearch() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) {
            // キーワードがURLなら直接再生
            val url = extractYoutubeUrl(query)
            if (url != null) openPlayer(url, null, null)
            return
        }
        extractYoutubeUrl(query)?.let {
            openPlayer(it, null, null)
            return
        }
        lastQuery = query
        val musicOnly = Store.musicSearchOnly(this)
        lastMusicOnly = musicOnly
        searchHasNext = false
        loadingMore = false
        refreshLoadMoreFooter()
        progress.visibility = View.VISIBLE
        setStatus("検索中: $query" + if (musicOnly) " (音楽のみ)" else "")
        YouTubeRepository.search(query, musicOnly) { results, error, hasNext ->
            progress.visibility = View.GONE
            if (error != null) {
                setError("検索: $query", "検索に失敗: ${error.summary}", error.detail)
            } else {
                Store.addSearchHistory(this, query, musicOnly)
                mode = Mode.SEARCH
                refreshPlaylistModeButtons()
                refreshLatestButton()
                items = results.toMutableList()
                searchHasNext = hasNext
                resultAdapter.notifyDataSetChanged()
                refreshLoadMoreFooter()
                setStatus("${results.size}件 (タップで再生)")
            }
        }
    }

    /** 検索結果/チャンネル動画の追加読み込み。スクロール末尾と「もっと見る」から。 */
    private fun loadMoreResults(reason: String) {
        if (loadingMore) return
        if (mode == Mode.CHANNEL_VIDEOS) {
            loadMoreChannelVideos(reason)
            return
        }
        if (mode != Mode.SEARCH || !searchHasNext || lastQuery.isEmpty()) return
        loadingMore = true
        refreshLoadMoreFooter()
        DiagLog.log("main", "追加読み込み開始 ($reason) 現在${items.size}件")
        YouTubeRepository.searchMore(lastQuery, lastMusicOnly) { more, error, hasNext ->
            loadingMore = false
            if (error != null) {
                searchHasNext = hasNext
                refreshLoadMoreFooter()
                setError("検索の追加読み込み", "追加読み込みに失敗: ${error.summary}", error.detail)
                return@searchMore
            }
            val known = items.map { it.url }.toHashSet()
            val added = more.filter { known.add(it.url) }
            items.addAll(added)
            searchHasNext = hasNext && added.isNotEmpty()
            resultAdapter.notifyDataSetChanged()
            refreshLoadMoreFooter()
            DiagLog.log(
                "main",
                "追加読み込み完了 +${added.size}件 合計${items.size}件 次ページ=${if (searchHasNext) "有" else "無"}"
            )
            setStatus(
                "${items.size}件 (タップで再生)" +
                    if (searchHasNext) " スクロールで続きを表示" else ""
            )
        }
    }

    private fun refreshLoadMoreFooter() {
        if (!::loadMoreButton.isInitialized) return
        val hasNext = when (mode) {
            Mode.SEARCH -> searchHasNext
            Mode.CHANNEL_VIDEOS -> channelHasNext
            else -> false
        }
        loadMoreButton.visibility =
            if (hasNext || loadingMore) View.VISIBLE else View.GONE
        loadMoreButton.text = if (loadingMore) "読み込み中…" else "もっと見る (現在${items.size}件)"
        loadMoreButton.isEnabled = !loadingMore
    }

    private fun openRound() {
        val intent = Intent(this, RoundActivity::class.java).apply {
            val q = searchInput.text.toString().trim().ifEmpty { lastQuery }
            if (q.isNotEmpty() && extractYoutubeUrl(q) == null) {
                putExtra(RoundActivity.EXTRA_QUERY, q)
            }
            // まるチャーム実績: 別タスクとして丸画面へ投げる
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val displayManager = getSystemService(DisplayManager::class.java)
        val allIds = runCatching {
            displayManager?.displays?.joinToString(",") { it.displayId.toString() }
        }.getOrNull() ?: "(取得失敗)"
        val roundDisplay = runCatching {
            displayManager?.getDisplay(RoundLaunch.ROUND_DISPLAY_ID)
        }.getOrNull()
        DiagLog.log(
            "round",
            "起動試行 displays=[$allIds] display2=" +
                if (roundDisplay == null) "なし"
                else "state=${roundDisplay.state} name=${roundDisplay.name}"
        )
        if (roundDisplay == null) {
            // エミュレータ等 displayId=2 が無い環境: 理由を出して通常起動
            DiagLog.log("round", "displayId=2が無いため通常起動にフォールバック")
            setError(
                "丸画面で開く",
                "丸画面 (displayId=2) が見つからないため通常起動します (displays=[$allIds])",
            )
            startActivity(intent)
            return
        }
        try {
            startActivity(intent, RoundLaunch.options().toBundle())
            DiagLog.log("round", "起動を投げた (displayId=2, 466x466, 全画面モード)")
            setStatus(
                "丸画面へ起動を投げました (display2 state=${roundDisplay.state})。" +
                    "閉じて確認してください。映らない場合は「診断をコピー」を貼ってください"
            )
        } catch (e: Exception) {
            DiagLog.log("round", "起動例外 ${e.javaClass.simpleName}: ${e.message} -> 通常起動")
            setError(
                "丸画面で開く",
                "丸画面で開けなかったため通常起動します: ${e.javaClass.simpleName} ${e.message}",
                "${e.javaClass.name}: ${e.message}",
            )
            startActivity(intent)
        }
    }

    private fun openPlayer(
        url: String, title: String?, thumbnailUrl: String?, resumeMs: Long = 0L,
        route: String = "メイン画面タップ",
        playOnOpen: Boolean = true,
    ) {
        DiagLog.log("main", "プレイヤー起動 host=${DiagLog.hostOf(url)} resume=${resumeMs}ms")
        // 既存プレイヤーの終了待ち等で開くまで間がある場合も、タップが
        // 効いたことが分かるよう先に表示する (0.9)
        setStatus("再生を開いています…")
        val tapMs = android.os.SystemClock.elapsedRealtime()
        // 同じ動画が再生中 (丸画面・裏再生含む) なら、作り直さず継続して開く (0.6)
        if (PlayerActivity.hasContinuable(url)) {
            DiagLog.log("main", "再生中の動画を継続してメイン画面で開く")
            // 0.9.7: 旧画面が先に破棄されてもセッションを解放させない
            PlayerActivity.prepareContinueOpen("メイン画面タップ($route)", url)
            runCatching {
                val intent = Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title)
                    putExtra(PlayerActivity.EXTRA_THUMBNAIL, thumbnailUrl)
                    putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
                    putExtra(PlayerActivity.EXTRA_TAP_MS, tapMs)
                    putExtra(PlayerActivity.EXTRA_CONTINUE, true)
                    // 一覧タップは再生の意思表示。一時停止/終了状態でも再生する (0.9)
                    putExtra(PlayerActivity.EXTRA_PLAY_ON_OPEN, playOnOpen)
                    putExtra(PlayerActivity.EXTRA_LAUNCH_ROUTE, route)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(0)
                startActivity(intent, options.toBundle())
            }.onFailure {
                DiagLog.log("main", "継続起動失敗 ${it.javaClass.simpleName} -> 通常起動")
            }
            return
        }
        // 既存プレイヤーが残っていたら終了させてから開く (二重生成防止)
        PlayerActivity.finishExistingThen {
            runCatching {
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title)
                    putExtra(PlayerActivity.EXTRA_THUMBNAIL, thumbnailUrl)
                    putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
                    putExtra(PlayerActivity.EXTRA_TAP_MS, tapMs)
                    putExtra(PlayerActivity.EXTRA_LAUNCH_ROUTE, route)
                })
            }
        }
    }

    private fun updateQualityLabel() {
        qualityLabel.text = "画質: ${Store.quality(this).label}"
    }

    /** 通知許可が無いときだけ許可ボタンを出す (0.5.2)。 */
    private fun refreshNotificationButton() {
        val button = notifButton ?: return
        val granted = android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        button.visibility = if (granted) View.GONE else View.VISIBLE
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2001) {
            val granted = grantResults.firstOrNull() ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            DiagLog.log("main", "通知許可結果 granted=$granted")
            refreshNotificationButton()
            setStatus(
                if (granted) "通知を許可しました。裏再生中に通知と停止ボタンが出ます"
                else "通知は許可されませんでした。音声継続自体は有効です"
            )
        }
    }

    private fun requestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2001
            )
        }
    }

    // ---- 0.5: 履歴・再生リスト表示 ----

    private fun refreshLatestButton() {
        val showChannelActions =
            mode == Mode.CHANNELS && Store.channels(this).isNotEmpty()
        latestButton?.visibility = if (showChannelActions) View.VISIBLE else View.GONE
        allChannelsButton?.visibility = if (showChannelActions) View.VISIBLE else View.GONE
        playChannelButton?.visibility =
            if (mode == Mode.CHANNEL_VIDEOS && items.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun refreshPlaylistModeButtons() {
        refreshLatestButton()
        shuffleButton?.text = "🔀 シャッフル: " +
            if (Store.shuffle(this)) "ON" else "OFF"
        repeatButton?.text = "🔁 リピート: ${Store.repeatMode(this).label}"
        playlistModeRow?.visibility =
            if (mode == Mode.PLAYLIST_ITEMS || mode == Mode.PLAYLISTS) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    private fun showSearchResults() {
        mode = Mode.SEARCH
        refreshPlaylistModeButtons()
        resultAdapter.notifyDataSetChanged()
        refreshLoadMoreFooter()
        setStatus(if (items.isEmpty()) "検索結果はまだありません" else "${items.size}件 (タップで再生、長押しでリスト追加)")
    }

    private fun showHistory() {
        mode = Mode.HISTORY
        refreshPlaylistModeButtons()
        historyEntries = Store.history(this)
        items = historyEntries.map { it.item }.toMutableList()
        resultAdapter.notifyDataSetChanged()
        refreshLoadMoreFooter()
        setStatus(
            if (historyEntries.isEmpty()) "履歴はまだありません"
            else "履歴 ${historyEntries.size}件 (タップで続きから、長押しで削除)"
        )
        DiagLog.log("main", "履歴表示 ${historyEntries.size}件")
    }

    private fun showPlaylists() {
        mode = Mode.PLAYLISTS
        refreshPlaylistModeButtons()
        playlists = Store.playlists(this)
        items = playlists.map {
            VideoItem("", "📃 ${it.name}", "${it.items.size}件", -1, it.items.firstOrNull()?.thumbnailUrl)
        }.toMutableList()
        resultAdapter.notifyDataSetChanged()
        refreshLoadMoreFooter()
        setStatus("再生リスト ${playlists.size}件 (タップで開く、長押しで削除。作成は動画の長押しから)")
        DiagLog.log("main", "再生リスト一覧 ${playlists.size}件")
    }

    private fun showPlaylistItems(id: String) {
        val list = Store.playlists(this).firstOrNull { it.id == id }
        if (list == null) {
            showPlaylists()
            return
        }
        mode = Mode.PLAYLIST_ITEMS
        refreshPlaylistModeButtons()
        currentPlaylist = list
        items = list.items.toMutableList()
        resultAdapter.notifyDataSetChanged()
        refreshLoadMoreFooter()
        setStatus("📃 ${list.name} ${list.items.size}件 (タップで連続再生、長押しで削除)")
        DiagLog.log("main", "リスト表示 件数=${list.items.size}")
    }

    // ---- 0.7: 登録チャンネル・新着・検索履歴 ----

    private fun showChannels() {
        mode = Mode.CHANNELS
        refreshPlaylistModeButtons()
        channelSubs = Store.channels(this)
        items = channelSubs.map {
            VideoItem(it.url, "🔔 ${it.name}", "登録チャンネル", -1, it.avatarUrl)
        }.toMutableList()
        resultAdapter.notifyDataSetChanged()
        refreshLoadMoreFooter()
        setStatus(
            if (channelSubs.isEmpty()) {
                "登録チャンネルはまだありません。検索結果やプレイヤーから登録できます"
            } else {
                "登録チャンネル ${channelSubs.size}件 (タップで動画一覧、長押しで再生/解除)"
            }
        )
        DiagLog.log("main", "登録チャンネル一覧 ${channelSubs.size}件")
    }

    private fun showChannelVideos(channel: ChannelSub) {
        currentChannel = channel
        progress.visibility = View.VISIBLE
        setStatus("${channel.name} の動画を読み込み中…")
        YouTubeRepository.channelVideos(channel.url) { name, avatar, videos, error, hasNext ->
            progress.visibility = View.GONE
            if (error != null) {
                setError("チャンネル動画: ${channel.name}", "取得に失敗: ${error.summary}", error.detail)
                return@channelVideos
            }
            if (!name.isNullOrBlank()) {
                Store.refreshChannelInfo(this, channel.url, name, avatar)
            }
            mode = Mode.CHANNEL_VIDEOS
            refreshPlaylistModeButtons()
            items = videos.toMutableList()
            channelHasNext = hasNext
            resultAdapter.notifyDataSetChanged()
            refreshLoadMoreFooter()
            setStatus("${name ?: channel.name} ${videos.size}件 (タップで再生)")
        }
    }

    private fun loadMoreChannelVideos(reason: String) {
        val channel = currentChannel ?: return
        if (!channelHasNext || loadingMore) return
        loadingMore = true
        refreshLoadMoreFooter()
        DiagLog.log("main", "チャンネル追加読み込み開始 ($reason) 現在${items.size}件")
        YouTubeRepository.channelVideosMore(channel.url) { more, error, hasNext ->
            loadingMore = false
            if (error != null) {
                channelHasNext = hasNext
                refreshLoadMoreFooter()
                setError("チャンネル動画の追加読み込み", "追加読み込みに失敗: ${error.summary}", error.detail)
                return@channelVideosMore
            }
            val known = items.map { it.url }.toHashSet()
            val added = more.filter { known.add(it.url) }
            items.addAll(added)
            channelHasNext = hasNext && added.isNotEmpty()
            resultAdapter.notifyDataSetChanged()
            refreshLoadMoreFooter()
            DiagLog.log(
                "main",
                "チャンネル追加読み込み完了 +${added.size}件 合計${items.size}件" +
                    " 次ページ=${if (channelHasNext) "有" else "無"}"
            )
            setStatus("${channel.name} ${items.size}件 (タップで再生)")
        }
    }

    private fun showLatest() {
        val channels = Store.channels(this)
        if (channels.isEmpty()) {
            setStatus("登録チャンネルがありません")
            return
        }
        progress.visibility = View.VISIBLE
        setStatus("登録チャンネルの新着を集めています (${channels.size}件)…")
        YouTubeRepository.latestFromChannels(channels) { latest, error, okChannels ->
            progress.visibility = View.GONE
            if (error != null) {
                setError("新着まとめ", error.summary, error.detail)
                return@latestFromChannels
            }
            mode = Mode.LATEST
            refreshPlaylistModeButtons()
            items = latest.toMutableList()
            resultAdapter.notifyDataSetChanged()
            refreshLoadMoreFooter()
            setStatus("新着まとめ ${latest.size}件 (成功${okChannels}/${channels.size}チャンネル、タップで再生)")
        }
    }

    /**
     * 登録チャンネル全般をまとめて再生する (0.9.4、補助入口)。
     * 各チャンネル直近20件を新着順の1キューにし、すぐ再生を始める。
     */
    private fun playAllChannels() {
        val channels = Store.channels(this)
        if (channels.isEmpty()) {
            setStatus("登録チャンネルがありません")
            return
        }
        progress.visibility = View.VISIBLE
        setStatus("登録チャンネルの動画を集めています (${channels.size}件)…")
        DiagLog.log("main", "登録チャンネル全般再生 ${channels.size}チャンネル")
        YouTubeRepository.allChannelVideos(channels) { videos, error, okChannels ->
            progress.visibility = View.GONE
            if (error != null || videos.isEmpty()) {
                setError(
                    "登録チャンネル全般再生",
                    error?.summary ?: "動画を取得できませんでした。時間を置いて再試行してください",
                    error?.detail ?: "",
                )
                return@allChannelVideos
            }
            mode = Mode.ALL_CHANNELS
            items = videos.toMutableList()
            resultAdapter.notifyDataSetChanged()
            refreshPlaylistModeButtons()
            refreshLoadMoreFooter()
            setStatus(
                "登録チャンネル全般 ${videos.size}件 " +
                    "(成功${okChannels}/${channels.size}チャンネル)"
            )
            startQueuePlayback(videos, "登録チャンネル全般")
        }
    }

    /** 動画一覧表示中のチャンネルを、取得済み一覧のまま続けて再生する (0.9.4)。 */
    private fun playCurrentChannel() {
        val channel = currentChannel ?: return
        if (items.isEmpty()) {
            playChannel(channel)
            return
        }
        DiagLog.log("main", "このチャンネルを再生 ${channel.name} ${items.size}件")
        startQueuePlayback(items, channel.name)
    }

    /**
     * 登録チャンネルを選んで、そのチャンネルの動画/曲を続けて再生する (0.9.4)。
     * 一覧を開かずワンタップで流れるよう、取得できたらすぐ再生を始める。
     */
    private fun playChannel(channel: ChannelSub) {
        currentChannel = channel
        progress.visibility = View.VISIBLE
        setStatus("${channel.name} の動画を読み込み中…")
        DiagLog.log("main", "チャンネル再生開始 ${channel.name}")
        YouTubeRepository.channelVideos(channel.url) { name, avatar, videos, error, hasNext ->
            progress.visibility = View.GONE
            if (error != null || videos.isEmpty()) {
                setError(
                    "チャンネル再生: ${channel.name}",
                    "取得に失敗: " + (error?.summary ?: "動画が見つかりませんでした"),
                    error?.detail ?: "",
                )
                return@channelVideos
            }
            if (!name.isNullOrBlank()) {
                Store.refreshChannelInfo(this, channel.url, name, avatar)
            }
            mode = Mode.CHANNEL_VIDEOS
            items = videos.toMutableList()
            channelHasNext = hasNext
            resultAdapter.notifyDataSetChanged()
            refreshPlaylistModeButtons()
            refreshLoadMoreFooter()
            setStatus("${name ?: channel.name} ${videos.size}件を再生します")
            startQueuePlayback(videos, name ?: channel.name)
        }
    }

    /** キューを設定して再生開始。シャッフルONなら開始曲もランダムに選ぶ。 */
    private fun startQueuePlayback(videos: List<VideoItem>, queueName: String) {
        if (videos.isEmpty()) return
        val startIndex = if (Store.shuffle(this)) videos.indices.random() else 0
        PlayQueue.set(queueName, videos, startIndex)
        val item = videos[startIndex]
        DiagLog.log(
            "main",
            "キュー再生開始 name=$queueName 件数=${videos.size} 開始index=$startIndex " +
                "シャッフル=${if (Store.shuffle(this)) "ON" else "OFF"}"
        )
        openPlayer(item.url, item.title, item.thumbnailUrl, route = "登録チャンネル再生")
    }

    private fun showSearchHistory() {
        mode = Mode.SEARCH_HISTORY
        refreshPlaylistModeButtons()
        searchHistoryEntries = Store.searchHistory(this)
        items = searchHistoryEntries.map {
            VideoItem(
                "",
                (if (it.musicOnly) "🎵 " else "🔍 ") + it.query,
                if (it.musicOnly) "音楽のみ検索" else "通常検索",
                -1,
                null,
            )
        }.toMutableList()
        resultAdapter.notifyDataSetChanged()
        refreshLoadMoreFooter()
        setStatus(
            if (searchHistoryEntries.isEmpty()) "検索履歴はまだありません"
            else "検索履歴 ${searchHistoryEntries.size}件 (タップで再検索、長押しで削除)"
        )
        DiagLog.log("main", "検索履歴表示 ${searchHistoryEntries.size}件")
    }

    /** 検索結果・履歴などからチャンネル登録/解除する (0.7)。 */
    private fun toggleSubscribe(item: VideoItem) {
        val channelUrl = item.uploaderUrl
        if (channelUrl.isNullOrBlank()) {
            Toast.makeText(this, "チャンネル情報が無い動画です", Toast.LENGTH_SHORT).show()
            return
        }
        if (Store.isSubscribed(this, channelUrl)) {
            Store.unsubscribe(this, channelUrl)
            Toast.makeText(this, "「${item.uploader}」の登録を解除しました", Toast.LENGTH_SHORT).show()
        } else {
            Store.subscribe(
                this,
                ChannelSub(channelUrl, item.uploader, null, System.currentTimeMillis()),
            )
            Toast.makeText(this, "「${item.uploader}」を登録しました", Toast.LENGTH_SHORT).show()
        }
        if (mode == Mode.CHANNELS) showChannels()
    }

    private fun subscribeLabel(item: VideoItem): String =
        if (Store.isSubscribed(this, item.uploaderUrl)) "チャンネル登録を解除"
        else "チャンネル登録"

    private fun onListItemClick(position: Int) {
        when (mode) {
            Mode.SEARCH -> {
                val item = items.getOrNull(position) ?: return
                PlayQueue.set("検索結果", items, position)
                openPlayer(item.url, item.title, item.thumbnailUrl)
            }
            Mode.HISTORY -> {
                val entry = historyEntries.getOrNull(position) ?: return
                PlayQueue.set("履歴", items, position)
                DiagLog.log("main", "続きから再生 pos=${entry.positionMs}ms")
                openPlayer(entry.item.url, entry.item.title, entry.item.thumbnailUrl, entry.positionMs)
            }
            Mode.PLAYLISTS -> {
                val list = playlists.getOrNull(position) ?: return
                showPlaylistItems(list.id)
            }
            Mode.PLAYLIST_ITEMS -> {
                val item = items.getOrNull(position) ?: return
                PlayQueue.set(currentPlaylist?.name ?: "再生リスト", items, position)
                openPlayer(item.url, item.title, item.thumbnailUrl)
            }
            Mode.CHANNELS -> {
                val channel = channelSubs.getOrNull(position) ?: return
                showChannelVideos(channel)
            }
            Mode.CHANNEL_VIDEOS -> {
                val item = items.getOrNull(position) ?: return
                PlayQueue.set(currentChannel?.name ?: "チャンネル", items, position)
                openPlayer(item.url, item.title, item.thumbnailUrl)
            }
            Mode.LATEST -> {
                val item = items.getOrNull(position) ?: return
                PlayQueue.set("新着まとめ", items, position)
                openPlayer(item.url, item.title, item.thumbnailUrl)
            }
            Mode.ALL_CHANNELS -> {
                val item = items.getOrNull(position) ?: return
                PlayQueue.set("登録チャンネル全般", items, position)
                openPlayer(item.url, item.title, item.thumbnailUrl)
            }
            Mode.SEARCH_HISTORY -> {
                val entry = searchHistoryEntries.getOrNull(position) ?: return
                Store.setMusicSearchOnly(this, entry.musicOnly)
                musicSearchButtonRef?.text = "🎵 音楽のみ: " +
                    if (entry.musicOnly) "ON" else "OFF"
                searchInput.setText(entry.query)
                doSearch()
            }
        }
    }

    private fun onListItemLongClick(position: Int) {
        when (mode) {
            Mode.SEARCH, Mode.CHANNEL_VIDEOS, Mode.LATEST, Mode.ALL_CHANNELS -> {
                val item = items.getOrNull(position) ?: return
                AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(arrayOf("再生リストに追加", subscribeLabel(item))) { _, which ->
                        if (which == 0) showAddToPlaylistDialog(item)
                        else toggleSubscribe(item)
                    }
                    .show()
            }
            Mode.PLAYLIST_ITEMS -> {
                val item = items.getOrNull(position) ?: return
                val list = currentPlaylist ?: return
                AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(
                        arrayOf(
                            "上へ移動", "下へ移動", "再生リストに追加",
                            "このリストから削除", subscribeLabel(item),
                        )
                    ) { _, which ->
                        when (which) {
                            0 -> {
                                Store.movePlaylistItem(this, list.id, position, -1)
                                showPlaylistItems(list.id)
                            }
                            1 -> {
                                Store.movePlaylistItem(this, list.id, position, +1)
                                showPlaylistItems(list.id)
                            }
                            2 -> showAddToPlaylistDialog(item)
                            3 -> {
                                Store.removeFromPlaylist(this, list.id, item.url)
                                showPlaylistItems(list.id)
                            }
                            4 -> toggleSubscribe(item)
                        }
                    }
                    .show()
            }
            Mode.HISTORY -> {
                val entry = historyEntries.getOrNull(position) ?: return
                AlertDialog.Builder(this)
                    .setTitle(entry.item.title)
                    .setItems(
                        arrayOf(
                            "履歴から削除", "履歴を全部削除", "再生リストに追加",
                            subscribeLabel(entry.item),
                        )
                    ) { _, which ->
                        when (which) {
                            0 -> { Store.removeHistory(this, entry.item.url); showHistory() }
                            1 -> { Store.clearHistory(this); showHistory() }
                            2 -> showAddToPlaylistDialog(entry.item)
                            3 -> toggleSubscribe(entry.item)
                        }
                    }
                    .show()
            }
            Mode.PLAYLISTS -> {
                val list = playlists.getOrNull(position) ?: return
                AlertDialog.Builder(this)
                    .setTitle(list.name)
                    .setItems(arrayOf("名前を変更", "削除")) { _, which ->
                        if (which == 0) showRenamePlaylistDialog(list)
                        else {
                            AlertDialog.Builder(this)
                                .setTitle(list.name)
                                .setMessage("この再生リストを削除しますか？")
                                .setPositiveButton("削除") { _, _ ->
                                    Store.deletePlaylist(this, list.id)
                                    showPlaylists()
                                }
                                .setNegativeButton("キャンセル", null)
                                .show()
                        }
                    }
                    .show()
            }
            Mode.CHANNELS -> {
                val channel = channelSubs.getOrNull(position) ?: return
                AlertDialog.Builder(this)
                    .setTitle(channel.name)
                    .setItems(
                        arrayOf("▶ このチャンネルを再生", "動画一覧", "登録を解除")
                    ) { _, which ->
                        when (which) {
                            0 -> playChannel(channel)
                            1 -> showChannelVideos(channel)
                            else -> {
                                Store.unsubscribe(this, channel.url)
                                showChannels()
                            }
                        }
                    }
                    .show()
            }
            Mode.SEARCH_HISTORY -> {
                val entry = searchHistoryEntries.getOrNull(position) ?: return
                AlertDialog.Builder(this)
                    .setTitle(entry.query)
                    .setItems(arrayOf("履歴から削除", "検索履歴を全部削除")) { _, which ->
                        if (which == 0) {
                            Store.removeSearchHistory(this, entry.query, entry.musicOnly)
                        } else {
                            Store.clearSearchHistory(this)
                        }
                        showSearchHistory()
                    }
                    .show()
            }
        }
    }

    /** 再生リスト名の変更 (0.7)。 */
    private fun showRenamePlaylistDialog(list: Playlist) {
        val input = EditText(this).apply {
            setText(list.name)
            setSelection(text.length)
            hint = "新しい名前"
        }
        AlertDialog.Builder(this)
            .setTitle("リスト名を変更")
            .setView(input)
            .setPositiveButton("変更") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    Store.renamePlaylist(this, list.id, name)
                    showPlaylists()
                    setStatus("リスト名を「$name」に変更しました")
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun showAddToPlaylistDialog(item: VideoItem) {
        val lists = Store.playlists(this)
        val names = lists.map { "${it.name} (${it.items.size}件)" } + "＋ 新しいリストを作る"
        AlertDialog.Builder(this)
            .setTitle("再生リストに追加")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == lists.size) {
                    val created = Store.createPlaylist(this, "再生リスト${lists.size + 1}")
                    Store.addToPlaylist(this, created.id, item)
                    Toast.makeText(this, "「${created.name}」に追加しました", Toast.LENGTH_SHORT).show()
                } else {
                    val added = Store.addToPlaylist(this, lists[which].id, item)
                    Toast.makeText(
                        this,
                        if (added) "「${lists[which].name}」に追加しました" else "既に入っています",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun importPlaylist(url: String) {
        progress.visibility = View.VISIBLE
        setStatus("プレイリスト読み込み中…")
        YouTubeRepository.playlist(url) { name, playlistItems, error ->
            progress.visibility = View.GONE
            if (error != null || name == null) {
                setError("プレイリスト読み込み", "読み込みに失敗: ${error?.summary}", error?.detail)
            } else if (playlistItems.isEmpty()) {
                setError("プレイリスト読み込み", "プレイリストに動画がありませんでした")
            } else {
                val created = Store.createPlaylist(this, name, playlistItems)
                setStatus("「$name」(${playlistItems.size}件) を取り込みました")
                showPlaylistItems(created.id)
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val url = when (intent.action) {
            Intent.ACTION_SEND -> extractYoutubeUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
            Intent.ACTION_VIEW -> extractYoutubeUrl(intent.dataString)
            else -> null
        }
        if (url != null) {
            setStatus("リンクを受け取りました: $url")
            openPlayer(url, null, null, route = "共有/リンク")
        }
    }

    private fun setStatus(text: String) {
        status.text = text
        lastErrorReport = null
        copyErrorButton.visibility = View.GONE
    }

    private fun setError(operation: String, summary: String, detail: String? = null) {
        status.text = summary
        lastErrorReport = Ui.errorReport(this, operation, summary, detail)
        copyErrorButton.visibility = View.VISIBLE
    }

    private inner class ResultAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): VideoItem = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = items[position]
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, Ui.dp(this@MainActivity, 6f), 0, Ui.dp(this@MainActivity, 6f))
            }
            val thumb = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Ui.SURFACE)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, Ui.dp(this@MainActivity, 10f).toFloat())
                    }
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@MainActivity, 112f), Ui.dp(this@MainActivity, 63f)
                )
                tag = item.thumbnailUrl
            }
            ThumbLoader.load(item.thumbnailUrl) { bitmap: Bitmap? ->
                if (thumb.tag == item.thumbnailUrl && bitmap != null) thumb.setImageBitmap(bitmap)
            }
            row.addView(thumb)

            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@MainActivity, 12f), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(Ui.label(this@MainActivity, item.title, 15f).apply { maxLines = 2 })
            val meta = buildString {
                append(item.uploader)
                append("  ")
                append(if (item.isLive) "LIVE" else formatDuration(item.durationSec))
                if (item.isShort) append("  Shorts")
                if (mode == Mode.HISTORY) {
                    val pos = historyEntries.getOrNull(position)?.positionMs ?: 0L
                    if (pos > 0) append("  ▶ ${formatDuration(pos / 1000)}から")
                }
            }
            texts.addView(Ui.label(this@MainActivity, meta, 12f, Ui.MUTED))
            row.addView(texts)
            return row
        }
    }
}
