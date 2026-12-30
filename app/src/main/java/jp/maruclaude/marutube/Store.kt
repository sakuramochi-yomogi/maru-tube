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

/** 履歴1件。位置はミリ秒。 */
data class HistoryEntry(
    val item: VideoItem,
    val positionMs: Long,
    val updatedAt: Long,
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
    private const val KEY_HISTORY = "history"
    private const val KEY_PLAYLISTS = "playlists"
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

    // ---- JSON変換 ----

    private fun itemToJson(item: VideoItem): JSONObject = JSONObject().apply {
        put("url", item.url)
        put("title", item.title)
        put("uploader", item.uploader)
        put("duration", item.durationSec)
        put("thumb", item.thumbnailUrl ?: "")
        put("live", item.isLive)
        put("short", item.isShort)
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

    fun set(name: String, items: List<VideoItem>, index: Int) {
        this.name = name
        this.items = items
        this.index = index
        DiagLog.log("queue", "キュー設定 name=$name 件数=${items.size} index=$index")
    }

    fun clear() {
        name = ""
        items = emptyList()
        index = -1
    }

    fun current(): VideoItem? = items.getOrNull(index)
    fun next(): VideoItem? = items.getOrNull(index + 1)
    fun previous(): VideoItem? = items.getOrNull(index - 1)
    fun hasNext(): Boolean = next() != null
}
