package jp.maruclaude.marutube

/** バージョンはここ1か所で管理する。Extractorを上げる時は deps の jar と合わせてここも更新。 */
object Versions {
    const val APP = "0.2.1"
    const val EXTRACTOR = "v0.27.2"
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
)

data class VideoDetail(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    /** 再生用URL (有効期限があるため保存しない) */
    val streamUrl: String,
    /** 例: "360p MP4" / "HLS(ライブ)" */
    val streamLabel: String,
    val width: Int,
    val height: Int,
    val isLive: Boolean,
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
