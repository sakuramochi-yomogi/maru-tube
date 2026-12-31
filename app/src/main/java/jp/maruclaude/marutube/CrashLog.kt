package jp.maruclaude.marutube

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 未捕捉例外をアプリ内ファイルに保存し、次回起動時にメイン画面で
 * コピー可能な形で表示するための仕組み (0.2.1)。
 * クラッシュするとエラー画面自体が出せないため、原因を残すのが目的。
 */
object CrashLog {

    private const val FILE_NAME = "last-crash.txt"

    /** 現在表示中の画面名 (各ActivityがonResumeで更新)。 */
    @Volatile
    var currentScreen: String = "(不明)"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { save(appContext, thread, throwable) }
            // 保存したら本来の処理 (プロセス終了) に任せる
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private fun save(context: Context, thread: Thread, throwable: Throwable) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date())
        val stack = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }
            .toString().lines().take(80).joinToString("\n")
        val text = buildString {
            appendLine("まるチューブ クラッシュ記録")
            appendLine("日時: $time")
            appendLine("アプリ: ${Versions.app(context)} / Extractor ${Versions.EXTRACTOR}")
            appendLine("画面: $currentScreen")
            appendLine("スレッド: ${thread.name}")
            appendLine("例外: ${throwable.javaClass.name}: ${throwable.message}")
            var cause = throwable.cause
            var depth = 0
            while (cause != null && depth < 10) {
                appendLine("caused by: ${cause.javaClass.name}: ${cause.message}")
                cause = cause.cause
                depth++
            }
            appendLine("スタックトレース:")
            append(stack)
            appendLine()
            appendLine("--- 直近の診断ログ ---")
            append(DiagLog.dump(60))
        }
        File(context.filesDir, FILE_NAME).writeText(text)
    }

    fun read(context: Context): String? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }
}
