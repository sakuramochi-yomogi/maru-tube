package jp.maruclaude.marutube

import android.content.Context

/**
 * バージョン表示。アプリ版は固定文字列で持たず、APKのversionName
 * (build-manual.shのVERSION_NAME) をPackageManagerから読む (0.9)。
 * 固定文字列だと版上げ時の更新漏れで診断表示が古いままになるため。
 * Extractorを上げる時は deps の jar と合わせてここも更新。
 */
object Versions {
    const val EXTRACTOR = "v0.27.2"

    @Volatile
    private var cachedApp: String? = null

    /** 実際のversionName。取得できなければ「不明」。 */
    fun app(context: Context?): String {
        cachedApp?.let { return it }
        val name = context?.let {
            runCatching {
                it.packageManager.getPackageInfo(it.packageName, 0).versionName
            }.getOrNull()
        }?.takeIf { it.isNotBlank() } ?: return "不明"
        cachedApp = name
        return name
    }
}

/** エラー表示用: summaryは画面表示、detailはコピー用の例外チェーン全文。 */
data class AppError(val summary: String, val detail: String)

/** UIに渡す自前データ型。NewPipeExtractorの型はここより外に出さない。 */
data class VideoItem(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val isLive: Boolean = false,
    val isShort: Boolean = false,
    /** 投稿チャンネルのURL (0.7 チャンネル登録用)。分からなければnull。 */
    val uploaderUrl: String? = null,
    /** 投稿日時 (epoch ms)。新着まとめの並べ替え用。不明なら0。 */
    val uploadedAtMs: Long = 0L,
)

/** 選択された再生方式。プレイヤーはこれでMediaSourceの組み立て方を決める。 */
enum class PlaybackKind {
    /** 映像+音声が1本のURL */
    PROGRESSIVE,
    /** 映像のみ+音声のみをMergingMediaSourceで合体 */
    MERGED,
    /** DASHマニフェスト */
    DASH,
    /** HLSマニフェスト (ライブ/最後のフォールバック) */
    HLS,
    /** 音声のみ (Musicモード) */
    AUDIO_ONLY,
}

data class VideoDetail(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    /** 主再生用URL (一体型/映像のみ/DASH/HLS。有効期限があるため保存しない) */
    val streamUrl: String,
    /** 分離型の音声URL。MERGED以外はnull */
    val audioUrl: String? = null,
    val playbackKind: PlaybackKind = PlaybackKind.PROGRESSIVE,
    /** 例: "360p 一体型" / "720p 分離型" / "HLS" */
    val streamLabel: String,
    val width: Int,
    val height: Int,
    val isLive: Boolean,
    /** 主ストリームのMIMEタイプ (Extractorの形式から。分からなければnull) */
    val streamMimeType: String? = null,
    /** 分離型音声のMIMEタイプ */
    val audioMimeType: String? = null,
    /** 主ストリームのitag (403時の診断で映像/音声を特定するため。不明ならnull) */
    val streamItag: Int? = null,
    /** 分離型音声のitag (403時の診断用。不明ならnull) */
    val audioItag: Int? = null,
    /** 関連動画 (上下フリックで移動)。取得できない場合は空。 */
    val related: List<VideoItem> = emptyList(),
    /** 投稿チャンネルのURL (0.7 チャンネル登録用)。 */
    val uploaderUrl: String? = null,
    /** 投稿チャンネルのアイコンURL (登録時の表示用)。 */
    val uploaderAvatarUrl: String? = null,
)

fun formatDuration(sec: Long): String {
    if (sec < 0) return "--:--"
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** 共有テキストやURL文字列からYouTube動画URLを取り出す。見つからなければnull。 */
fun extractYoutubeUrl(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val trimmed = text.trim()
    val regex = Regex(
        """https?://(?:www\.|m\.)?(?:youtube\.com/(?:watch\?[^\s]*|shorts/[A-Za-z0-9_-]+|live/[A-Za-z0-9_-]+)|youtu\.be/[A-Za-z0-9_-]+(?:\?[^\s]*)?)"""
    )
    regex.find(trimmed)?.let { return it.value.trimEnd(')', ']', '」', '。') }
    // スキームなしで貼られた場合
    val bare = Regex(
        """(?:www\.|m\.)?(?:youtube\.com/(?:watch\?[^\s]*|shorts/[A-Za-z0-9_-]+)|youtu\.be/[A-Za-z0-9_-]+)"""
    )
    bare.find(trimmed)?.let { return "https://" + it.value }
    return null
}


/** YouTubeプレイリストURL (list=パラメータ付き) を取り出す。見つからなければnull。 */
fun extractPlaylistUrl(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val regex = Regex(
        """https?://(?:www\.|m\.)?youtube\.com/(?:playlist\?|watch\?)[^\s]*"""
    )
    val match = regex.find(text.trim()) ?: return null
    val url = match.value.trimEnd(')', ']', '」', '。')
    return if (url.contains("list=")) url else null
}
