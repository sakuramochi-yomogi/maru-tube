package jp.maruclaude.marutube

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 画質設定。分離型/一体型選択の上限として使う。AUDIOは音声のみ (Musicモード)。 */
enum class Quality(val label: String, val maxHeight: Int) {
    P720("720p", 720),
    P480("480p", 480),
    P360("360p", 360),
    AUDIO("音声のみ", 0),
    ;

    fun next(): Quality = entries[(ordinal + 1) % entries.size]

    /** 動画画質だけの循環 (0.5.2: 音声のみは一発切替ボタンに分離)。 */
    fun nextVideo(): Quality = when (this) {
        P720 -> P480
        P480 -> P360
        P360 -> P720
        AUDIO -> P720
    }
}

/** リピート再生モード (0.6.1)。OFF→全曲→1曲の順に切り替わる。 */
enum class RepeatMode(val label: String) {
    OFF("OFF"),
    ALL("全曲"),
    ONE("1曲"),
    ;

    fun next(): RepeatMode = entries[(ordinal + 1) % entries.size]
}

/** 履歴1件。位置はミリ秒。 */
data class HistoryEntry(
    val item: VideoItem,
    val positionMs: Long,
    val updatedAt: Long,
)

/** 登録チャンネル (0.7、ログインなし・端末内保存)。 */
data class ChannelSub(
    val url: String,
    val name: String,
    val avatarUrl: String?,
    val addedAt: Long,
)

/** 検索履歴1件 (0.7)。音楽のみ検索かどうかも保持する。 */
data class SearchHistoryEntry(
    val query: String,
    val musicOnly: Boolean,
    val at: Long,
)

/** 自作再生リスト。 */
data class Playlist(
    val id: String,
    val name: String,
    val items: MutableList<VideoItem>,
)

/**
 * 端末内保存 (SharedPreferences + JSON)。履歴・再生リスト・設定。
 * ストリームURLは有効期限があるため保存しない (動画ページURLだけ)。
 */
object Store {
    private const val PREFS = "marutube"
    private const val KEY_QUALITY = "quality"
    private const val KEY_FILL = "fill_mode"
    private const val KEY_BG_AUDIO = "background_audio"
    private const val KEY_MUSIC_SEARCH = "music_search_only"
    private const val KEY_SHUFFLE = "shuffle_play"
    private const val KEY_REPEAT = "repeat_mode"
    private const val KEY_HISTORY = "history"
    private const val KEY_PLAYLISTS = "playlists"
    private const val KEY_CHANNELS = "channel_subscriptions"
    private const val KEY_SEARCH_HISTORY = "search_history"
    private const val SEARCH_HISTORY_MAX = 30
    private const val HISTORY_MAX = 50

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun quality(context: Context): Quality =
        runCatching {
            Quality.valueOf(prefs(context).getString(KEY_QUALITY, Quality.P720.name)!!)
        }.getOrDefault(Quality.P720)

    fun setQuality(context: Context, quality: Quality) {
        prefs(context).edit().putString(KEY_QUALITY, quality.name).apply()
        DiagLog.log("store", "画質設定=${quality.label}")
    }

    fun fillMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FILL, false)

    fun setFillMode(context: Context, fill: Boolean) {
        prefs(context).edit().putBoolean(KEY_FILL, fill).apply()
        DiagLog.log("store", "表示モード=${if (fill) "フィル(全画面)" else "フィット"}")
    }

    /**
     * 画面OFF/フリップ閉じでも音声再生を継続するか (0.5.1、既定ON)。
     * 動画モードでも音だけ続ける。電池消費は増える (README参照)。
     */
    fun backgroundAudio(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BG_AUDIO, true)

    fun setBackgroundAudio(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BG_AUDIO, enabled).apply()
        DiagLog.log("store", "画面OFF音声継続=${if (enabled) "ON" else "OFF"}")
    }

    /** 音楽のみ検索 (0.5.2)。YouTube Musicの曲検索フィルタを使う。 */
    fun musicSearchOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MUSIC_SEARCH, false)

    fun setMusicSearchOnly(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MUSIC_SEARCH, enabled).apply()
        DiagLog.log("store", "音楽のみ検索=${if (enabled) "ON" else "OFF"}")
    }

    /** シャッフル (ランダム) 再生 (0.6.1)。再生リスト等のキューに効く。 */
    fun shuffle(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHUFFLE, false)

    fun setShuffle(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHUFFLE, enabled).apply()
        DiagLog.log("store", "シャッフル=${if (enabled) "ON" else "OFF"}")
    }

    /** リピート再生 (0.6.1)。OFF/全曲/1曲。 */
    fun repeatMode(context: Context): RepeatMode =
        runCatching {
            RepeatMode.valueOf(prefs(context).getString(KEY_REPEAT, RepeatMode.OFF.name)!!)
        }.getOrDefault(RepeatMode.OFF)

    fun setRepeatMode(context: Context, mode: RepeatMode) {
        prefs(context).edit().putString(KEY_REPEAT, mode.name).apply()
        DiagLog.log("store", "リピート=${mode.label}")
    }

    // ---- 履歴 ----

    fun history(context: Context): List<HistoryEntry> {
        val raw = prefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val item = itemFromJson(o) ?: return@mapNotNull null
                HistoryEntry(item, o.optLong("pos"), o.optLong("at"))
            }
        }.getOrDefault(emptyList())
    }

    /** 再生位置を保存する。同じ動画は先頭へ移動。ほぼ見終わっていたら位置は0に戻す。 */
    fun saveHistory(context: Context, item: VideoItem, positionMs: Long, durationMs: Long) {
        val pos = if (durationMs > 0 && positionMs > durationMs - 10_000) 0L else positionMs
        val entries = history(context).filter { it.item.url != item.url }.toMutableList()
        entries.add(0, HistoryEntry(item, pos, System.currentTimeMillis()))
        writeHistory(context, entries.take(HISTORY_MAX))
    }

    fun removeHistory(context: Context, url: String) {
        writeHistory(context, history(context).filter { it.item.url != url })
        DiagLog.log("store", "履歴削除 host=${DiagLog.hostOf(url)}")
    }

    fun clearHistory(context: Context) {
        prefs(context).edit().remove(KEY_HISTORY).apply()
        DiagLog.log("store", "履歴全削除")
    }

    private fun writeHistory(context: Context, entries: List<HistoryEntry>) {
        val array = JSONArray()
        for (e in entries) {
            array.put(itemToJson(e.item).apply {
                put("pos", e.positionMs)
                put("at", e.updatedAt)
            })
        }
        prefs(context).edit().putString(KEY_HISTORY, array.toString()).apply()
    }

    // ---- 再生リスト ----

    fun playlists(context: Context): List<Playlist> {
        val raw = prefs(context).getString(KEY_PLAYLISTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val itemsArray = o.optJSONArray("items") ?: JSONArray()
                val items = (0 until itemsArray.length()).mapNotNull { j ->
                    itemsArray.optJSONObject(j)?.let { itemFromJson(it) }
                }.toMutableList()
                Playlist(
                    o.optString("id").ifBlank { i.toString() },
                    o.optString("name").ifBlank { "(名前なし)" },
                    items,
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writePlaylists(context: Context, lists: List<Playlist>) {
        val array = JSONArray()
        for (list in lists) {
            val items = JSONArray()
            for (item in list.items) items.put(itemToJson(item))
            array.put(JSONObject().apply {
                put("id", list.id)
                put("name", list.name)
                put("items", items)
            })
        }
        prefs(context).edit().putString(KEY_PLAYLISTS, array.toString()).apply()
    }

    fun createPlaylist(context: Context, name: String, items: List<VideoItem> = emptyList()): Playlist {
        val list = Playlist(
            System.currentTimeMillis().toString(),
            name.ifBlank { "再生リスト" },
            items.toMutableList(),
        )
        writePlaylists(context, playlists(context) + list)
        DiagLog.log("store", "リスト作成 件数=${items.size}")
        return list
    }

    fun deletePlaylist(context: Context, id: String) {
        writePlaylists(context, playlists(context).filter { it.id != id })
        DiagLog.log("store", "リスト削除")
    }

    /** 追加できたらtrue、既に入っていたらfalse。 */
    fun addToPlaylist(context: Context, id: String, item: VideoItem): Boolean {
        val lists = playlists(context)
        val target = lists.firstOrNull { it.id == id } ?: return false
        if (target.items.any { it.url == item.url }) return false
        target.items.add(item)
        writePlaylists(context, lists)
        DiagLog.log("store", "リストへ追加 件数=${target.items.size}")
        return true
    }

    fun removeFromPlaylist(context: Context, id: String, url: String) {
        val lists = playlists(context)
        lists.firstOrNull { it.id == id }?.items?.removeAll { it.url == url }
        writePlaylists(context, lists)
        DiagLog.log("store", "リストから削除")
    }

    /** リスト名を変更する (0.7)。空名は無視。 */
    fun renamePlaylist(context: Context, id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val lists = playlists(context).map {
            if (it.id == id) Playlist(it.id, trimmed, it.items) else it
        }
        writePlaylists(context, lists)
        DiagLog.log("store", "リスト名変更")
    }

    /**
     * リスト内動画を上下へ移動する (0.7)。delta=-1で上、+1で下。
     * 移動できたら新しいindex、できなければ元のindexを返す。
     */
    fun movePlaylistItem(context: Context, id: String, index: Int, delta: Int): Int {
        val lists = playlists(context)
        val target = lists.firstOrNull { it.id == id } ?: return index
        val to = index + delta
        if (index !in target.items.indices || to !in target.items.indices) return index
        val item = target.items.removeAt(index)
        target.items.add(to, item)
        writePlaylists(context, lists)
        DiagLog.log("store", "リスト並べ替え index=$index->$to/${target.items.size}")
        return to
    }

    // ---- 登録チャンネル (0.7) ----

    fun channels(context: Context): List<ChannelSub> {
        val raw = prefs(context).getString(KEY_CHANNELS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url")
                if (url.isBlank()) return@mapNotNull null
                ChannelSub(
                    url,
                    o.optString("name").ifBlank { "(名前なし)" },
                    o.optString("avatar").ifBlank { null },
                    o.optLong("at"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun isSubscribed(context: Context, channelUrl: String?): Boolean =
        !channelUrl.isNullOrBlank() && channels(context).any { it.url == channelUrl }

    /** 登録できたらtrue、既に登録済みならfalse。 */
    fun subscribe(context: Context, channel: ChannelSub): Boolean {
        if (channel.url.isBlank()) return false
        val current = channels(context)
        if (current.any { it.url == channel.url }) return false
        writeChannels(context, current + channel)
        DiagLog.log("store", "チャンネル登録 ${channel.name} 登録数=${current.size + 1}")
        return true
    }

    fun unsubscribe(context: Context, channelUrl: String) {
        val current = channels(context)
        val removed = current.firstOrNull { it.url == channelUrl }
        writeChannels(context, current.filter { it.url != channelUrl })
        DiagLog.log("store", "チャンネル登録解除 ${removed?.name ?: ""} 登録数=${current.size - 1}")
    }

    /** 登録名・アイコンを最新情報で更新する (チャンネル取得成功時)。 */
    fun refreshChannelInfo(context: Context, url: String, name: String, avatarUrl: String?) {
        val current = channels(context)
        if (current.none { it.url == url }) return
        writeChannels(context, current.map {
            if (it.url == url) it.copy(
                name = name.ifBlank { it.name },
                avatarUrl = avatarUrl ?: it.avatarUrl,
            ) else it
        })
    }

    private fun writeChannels(context: Context, channels: List<ChannelSub>) {
        val array = JSONArray()
        for (c in channels) {
            array.put(JSONObject().apply {
                put("url", c.url)
                put("name", c.name)
                put("avatar", c.avatarUrl ?: "")
                put("at", c.addedAt)
            })
        }
        prefs(context).edit().putString(KEY_CHANNELS, array.toString()).apply()
    }

    // ---- 検索履歴 (0.7) ----

    fun searchHistory(context: Context): List<SearchHistoryEntry> {
        val raw = prefs(context).getString(KEY_SEARCH_HISTORY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val q = o.optString("q")
                if (q.isBlank()) return@mapNotNull null
                SearchHistoryEntry(q, o.optBoolean("music"), o.optLong("at"))
            }
        }.getOrDefault(emptyList())
    }

    /** キーワードを履歴の先頭へ。同じキーワード+音楽のみ区分は重複させない。 */
    fun addSearchHistory(context: Context, query: String, musicOnly: Boolean) {
        val q = query.trim()
        if (q.isEmpty()) return
        val entries = searchHistory(context)
            .filter { !(it.query == q && it.musicOnly == musicOnly) }
            .toMutableList()
        entries.add(0, SearchHistoryEntry(q, musicOnly, System.currentTimeMillis()))
        writeSearchHistory(context, entries.take(SEARCH_HISTORY_MAX))
        DiagLog.log("store", "検索履歴追加 件数=${minOf(entries.size, SEARCH_HISTORY_MAX)}")
    }

    fun removeSearchHistory(context: Context, query: String, musicOnly: Boolean) {
        writeSearchHistory(
            context,
            searchHistory(context).filter { !(it.query == query && it.musicOnly == musicOnly) },
        )
        DiagLog.log("store", "検索履歴削除")
    }

    fun clearSearchHistory(context: Context) {
        prefs(context).edit().remove(KEY_SEARCH_HISTORY).apply()
        DiagLog.log("store", "検索履歴全削除")
    }

    private fun writeSearchHistory(context: Context, entries: List<SearchHistoryEntry>) {
        val array = JSONArray()
        for (e in entries) {
            array.put(JSONObject().apply {
                put("q", e.query)
                put("music", e.musicOnly)
                put("at", e.at)
            })
        }
        prefs(context).edit().putString(KEY_SEARCH_HISTORY, array.toString()).apply()
    }

    // ---- JSON変換 ----

    private fun itemToJson(item: VideoItem): JSONObject = JSONObject().apply {
        put("url", item.url)
        put("title", item.title)
        put("uploader", item.uploader)
        put("duration", item.durationSec)
        put("thumb", item.thumbnailUrl ?: "")
        put("live", item.isLive)
        put("short", item.isShort)
        put("uploaderUrl", item.uploaderUrl ?: "")
        put("uploadedAt", item.uploadedAtMs)
    }

    private fun itemFromJson(o: JSONObject): VideoItem? {
        val url = o.optString("url")
        if (url.isBlank()) return null
        return VideoItem(
            url = url,
            title = o.optString("title").ifBlank { "(タイトルなし)" },
            uploader = o.optString("uploader"),
            durationSec = o.optLong("duration", -1),
            thumbnailUrl = o.optString("thumb").ifBlank { null },
            isLive = o.optBoolean("live"),
            isShort = o.optBoolean("short"),
            uploaderUrl = o.optString("uploaderUrl").ifBlank { null },
            uploadedAtMs = o.optLong("uploadedAt"),
        )
    }
}

/**
 * 再生キュー (メモリ内)。検索結果・再生リスト・履歴から再生するときに
 * 一覧と現在位置をプレイヤーへ渡す。上下フリック/ボタン長押しの次・前と、
 * リスト連続再生に使う。プロセスが死んだら消えるが、その場合は関連動画で代替。
 */
object PlayQueue {
    var name: String = ""
    var items: List<VideoItem> = emptyList()
    var index: Int = -1

    /**
     * シャッフル時の「前へ」用に、辿ってきたindexの履歴を持つ (0.6.1)。
     * ランダムに飛んだ先から前へ戻ると、実際に聴いていた曲へ戻れる。
     */
    private val shuffleHistory = mutableListOf<Int>()

    fun set(name: String, items: List<VideoItem>, index: Int) {
        this.name = name
        this.items = items
        this.index = index
        shuffleHistory.clear()
        DiagLog.log("queue", "キュー設定 name=$name 件数=${items.size} index=$index")
    }

    fun clear() {
        name = ""
        items = emptyList()
        index = -1
        shuffleHistory.clear()
    }

    fun current(): VideoItem? = items.getOrNull(index)

    /** 次曲の選択結果。reasonは診断ログ用 (順番/シャッフル/リピート等)。 */
    data class Advance(val item: VideoItem, val newIndex: Int, val reason: String)

    /**
     * 次の曲を選ぶ (0.6.1 シャッフル/リピート対応)。indexはまだ動かさない。
     * - リピート1曲は自動遷移 (曲の終了時) のときだけ同じ曲を返す。
     *   手動の「次へ」は通常通り次曲へ進む。
     * - シャッフルONなら現在と違う曲をランダムに選ぶ (同じ曲の連続なし)。
     * - 順番再生で最後まで来たら、リピート全曲なら先頭へ戻り、OFFならnull。
     */
    fun peekNext(shuffle: Boolean, repeat: RepeatMode, autoAdvance: Boolean): Advance? {
        if (items.isEmpty() || index !in items.indices) return null
        if (autoAdvance && repeat == RepeatMode.ONE) {
            return Advance(items[index], index, "リピート1曲")
        }
        if (shuffle && items.size > 1) {
            var candidate = index
            while (candidate == index) {
                candidate = items.indices.random()
            }
            return Advance(items[candidate], candidate, "シャッフル")
        }
        if (index + 1 < items.size) {
            return Advance(items[index + 1], index + 1, "順番")
        }
        if (repeat == RepeatMode.ALL) {
            // 1曲だけのリストでも全曲リピートなら同じ曲を繰り返す
            return Advance(items[0], 0, "リピート全曲で先頭へ")
        }
        if (shuffle && items.size == 1 && autoAdvance) {
            // シャッフルONで1曲だけなら繰り返しになる (止めたい場合はOFFに)
            return Advance(items[0], 0, "シャッフル(1曲のみ)")
        }
        return null
    }

    /** peekNextの結果を確定し、シャッフル履歴へ現在位置を積む。 */
    fun commitNext(advance: Advance, shuffle: Boolean) {
        if (shuffle && advance.newIndex != index) {
            shuffleHistory.add(index)
            if (shuffleHistory.size > 200) shuffleHistory.removeAt(0)
        }
        index = advance.newIndex
    }

    /**
     * 前の曲を選ぶ。シャッフル中は実際に辿ってきた履歴を戻る。
     * 履歴が無ければ順番の前へ (先頭でリピート全曲なら末尾へ)。
     */
    fun peekPrevious(shuffle: Boolean, repeat: RepeatMode): Advance? {
        if (items.isEmpty() || index !in items.indices) return null
        if (shuffle) {
            val prev = shuffleHistory.lastOrNull()
            if (prev != null && prev in items.indices && prev != index) {
                return Advance(items[prev], prev, "シャッフル履歴を戻る")
            }
        }
        if (index - 1 >= 0) {
            return Advance(items[index - 1], index - 1, "順番")
        }
        if (repeat == RepeatMode.ALL && items.size > 1) {
            return Advance(items[items.lastIndex], items.lastIndex, "リピート全曲で末尾へ")
        }
        return null
    }

    /** peekPreviousの結果を確定する。シャッフル履歴から戻った分を取り除く。 */
    fun commitPrevious(advance: Advance, shuffle: Boolean) {
        if (shuffle && shuffleHistory.lastOrNull() == advance.newIndex) {
            shuffleHistory.removeAt(shuffleHistory.lastIndex)
        }
        index = advance.newIndex
    }

    /** シャッフル切替時に履歴を捨てる (ON/OFFどちらの方向でも)。 */
    fun resetShuffleHistory() {
        shuffleHistory.clear()
    }
}
