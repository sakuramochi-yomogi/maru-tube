package jp.maruclaude.marutube

import android.app.Activity
import android.app.AlertDialog
import android.hardware.display.DisplayManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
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
    private var items: List<VideoItem> = emptyList()
    private var lastQuery: String = ""

    // 0.5: リスト表示モード
    private enum class Mode { SEARCH, HISTORY, PLAYLISTS, PLAYLIST_ITEMS }
    private var mode = Mode.SEARCH
    private var historyEntries: List<HistoryEntry> = emptyList()
    private var playlists: List<Playlist> = emptyList()
    private var currentPlaylist: Playlist? = null
    private lateinit var qualityLabel: TextView
    private var notifButton: android.widget.Button? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.currentScreen = "メイン画面"
        setContentView(buildLayout())
        DiagLog.log("main", "onCreate ${DiagLog.displayInfo(this)}")
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        CrashLog.currentScreen = "メイン画面"
        DiagLog.log("main", "onResume ${DiagLog.displayInfo(this)}")
        if (::qualityLabel.isInitialized) updateQualityLabel()
        refreshNotificationButton()
        when (mode) {
            Mode.HISTORY -> showHistory()
            Mode.PLAYLISTS -> showPlaylists()
            Mode.PLAYLIST_ITEMS -> currentPlaylist?.let { showPlaylistItems(it.id) }
            Mode.SEARCH -> {}
        }
    }

    override fun onPause() {
        DiagLog.log("main", "onPause")
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun buildLayout(): View {
        val pad = Ui.dp(this, 16f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(pad, pad, pad, pad)
        }

        root.addView(Ui.label(this, "まるチューブ", 24f, bold = true))
        root.addView(Ui.selectable(Ui.label(this, Ui.diagnostics(this), 11f, Ui.MUTED)).apply {
            setPadding(0, Ui.dp(this@MainActivity, 2f), 0, Ui.dp(this@MainActivity, 12f))
        })

        // 前回クラッシュ記録があれば最上部に表示 (コピー・消去可能)
        CrashLog.read(this)?.let { crashText ->
            val crashSection = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.roundedBg(Color.rgb(60, 24, 24), 12f, this@MainActivity)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = Ui.dp(this@MainActivity, 12f) }
            }
            crashSection.addView(Ui.label(this, "前回クラッシュしました", 15f, bold = true))
            val crashLabel = Ui.selectable(Ui.label(this, crashText, 11f, Ui.MUTED))
            crashSection.addView(ScrollView(this).apply {
                addView(crashLabel)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@MainActivity, 160f)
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
        val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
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
        root.addView(searchRow)

        // 音楽のみ検索の切替 (0.5.2)。YouTube Musicの曲だけが並ぶ。
        val musicSearchButton = Ui.button(this, "").apply {
            fun refresh() {
                text = "🎵 音楽のみ検索: " +
                    if (Store.musicSearchOnly(this@MainActivity)) "ON (曲だけ)" else "OFF"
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        root.addView(musicSearchButton)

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
        root.addView(urlRow)

        // 丸画面ボタン
        val roundButton = Ui.button(this, "● 丸画面で開く", accent = true).apply {
            setOnClickListener { openRound() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 12f) }
        }
        root.addView(roundButton)

        // 診断コピー: 版・端末情報・直近ログ全文 (0.3)
        val diagButton = Ui.button(this, "診断をコピー").apply {
            setOnClickListener {
                DiagLog.log("main", "診断をコピー")
                Ui.copyToClipboard(this@MainActivity, "まるチューブ 診断報告", DiagLog.report(this@MainActivity))
                setStatus("診断をコピーしました。貼って送ってください")
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        root.addView(diagButton)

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
        root.addView(qualityRow)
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
        root.addView(bgAudioButton)

        // 通知許可の導線 (0.5.2): 許可が無いときだけ出す。
        // 許可が無いと裏再生の通知と停止ボタンが出ない。ダイアログは押したときだけ。
        notifButton = Ui.button(this, "通知を許可する (裏再生の通知・停止ボタン用)").apply {
            setOnClickListener {
                DiagLog.log("main", "通知許可ボタン")
                requestNotificationPermission()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(this@MainActivity, 8f) }
        }
        root.addView(notifButton)
        refreshNotificationButton()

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
        root.addView(modeRow)

        progress = ProgressBar(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = Ui.dp(this@MainActivity, 12f)
            }
        }
        root.addView(progress)

        status = Ui.selectable(Ui.label(this, "", 13f, Ui.MUTED)).apply {
            setPadding(0, Ui.dp(this@MainActivity, 10f), 0, Ui.dp(this@MainActivity, 6f))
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

        listView = ListView(this).apply {
            divider = null
            setBackgroundColor(Ui.BG)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setOnItemClickListener { _, _, position, _ -> onListItemClick(position) }
            setOnItemLongClickListener { _, _, position, _ ->
                onListItemLongClick(position)
                true
            }
        }
        root.addView(listView)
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
        progress.visibility = View.VISIBLE
        setStatus("検索中: $query" + if (musicOnly) " (音楽のみ)" else "")
        YouTubeRepository.search(query, musicOnly) { results, error ->
            progress.visibility = View.GONE
            if (error != null) {
                setError("検索: $query", "検索に失敗: ${error.summary}", error.detail)
            } else {
                mode = Mode.SEARCH
                items = results
                listView.adapter = ResultAdapter()
                setStatus("${results.size}件 (タップで再生)")
            }
        }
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
    ) {
        DiagLog.log("main", "プレイヤー起動 host=${DiagLog.hostOf(url)} resume=${resumeMs}ms")
        val tapMs = android.os.SystemClock.elapsedRealtime()
        // 既存プレイヤーが残っていたら終了させてから開く (二重生成防止)
        PlayerActivity.finishExistingThen {
            runCatching {
                startActivity(Intent(this, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title)
                    putExtra(PlayerActivity.EXTRA_THUMBNAIL, thumbnailUrl)
                    putExtra(PlayerActivity.EXTRA_RESUME_MS, resumeMs)
                    putExtra(PlayerActivity.EXTRA_TAP_MS, tapMs)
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

    private fun showSearchResults() {
        mode = Mode.SEARCH
        listView.adapter = ResultAdapter()
        setStatus(if (items.isEmpty()) "検索結果はまだありません" else "${items.size}件 (タップで再生、長押しでリスト追加)")
    }

    private fun showHistory() {
        mode = Mode.HISTORY
        historyEntries = Store.history(this)
        items = historyEntries.map { it.item }
        listView.adapter = ResultAdapter()
        setStatus(
            if (historyEntries.isEmpty()) "履歴はまだありません"
            else "履歴 ${historyEntries.size}件 (タップで続きから、長押しで削除)"
        )
        DiagLog.log("main", "履歴表示 ${historyEntries.size}件")
    }

    private fun showPlaylists() {
        mode = Mode.PLAYLISTS
        playlists = Store.playlists(this)
        items = playlists.map {
            VideoItem("", "📃 ${it.name}", "${it.items.size}件", -1, it.items.firstOrNull()?.thumbnailUrl)
        }
        listView.adapter = ResultAdapter()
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
        currentPlaylist = list
        items = list.items
        listView.adapter = ResultAdapter()
        setStatus("📃 ${list.name} ${list.items.size}件 (タップで連続再生、長押しで削除)")
        DiagLog.log("main", "リスト表示 件数=${list.items.size}")
    }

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
        }
    }

    private fun onListItemLongClick(position: Int) {
        when (mode) {
            Mode.SEARCH, Mode.PLAYLIST_ITEMS -> {
                val item = items.getOrNull(position) ?: return
                if (mode == Mode.PLAYLIST_ITEMS) {
                    AlertDialog.Builder(this)
                        .setTitle(item.title)
                        .setItems(arrayOf("再生リストに追加", "このリストから削除")) { _, which ->
                            if (which == 0) showAddToPlaylistDialog(item)
                            else {
                                currentPlaylist?.let {
                                    Store.removeFromPlaylist(this, it.id, item.url)
                                    showPlaylistItems(it.id)
                                }
                            }
                        }
                        .show()
                } else {
                    showAddToPlaylistDialog(item)
                }
            }
            Mode.HISTORY -> {
                val entry = historyEntries.getOrNull(position) ?: return
                AlertDialog.Builder(this)
                    .setTitle(entry.item.title)
                    .setItems(arrayOf("履歴から削除", "履歴を全部削除", "再生リストに追加")) { _, which ->
                        when (which) {
                            0 -> { Store.removeHistory(this, entry.item.url); showHistory() }
                            1 -> { Store.clearHistory(this); showHistory() }
                            2 -> showAddToPlaylistDialog(entry.item)
                        }
                    }
                    .show()
            }
            Mode.PLAYLISTS -> {
                val list = playlists.getOrNull(position) ?: return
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
            openPlayer(url, null, null)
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
                    Ui.dp(this@MainActivity, 128f), Ui.dp(this@MainActivity, 72f)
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
