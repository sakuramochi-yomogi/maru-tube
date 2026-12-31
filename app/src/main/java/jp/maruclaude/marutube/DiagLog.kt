package jp.maruclaude.marutube

import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 診断ログ (0.3): 時刻付きイベントを直近200件だけリングバッファ+ファイルに残す。
 * 「再生が途中で止まった」「丸画面に映らない」を実機から切り分けるための記録。
 * ストリームURL全体やトークンは記録しない (ホスト名のみ)。
 */
object DiagLog {

    private const val FILE_NAME = "diag-log.txt"
    private const val MAX_LINES = 200
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private var appContext: Context? = null
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.JAPAN)

    @Synchronized
    fun init(context: Context) {
        appContext = context.applicationContext
        if (file != null) return
        val f = File(context.applicationContext.filesDir, FILE_NAME)
        file = f
        runCatching {
            if (f.exists()) {
                f.readLines().takeLast(MAX_LINES).forEach { lines.addLast(it) }
            }
        }
    }

    @Synchronized
    fun log(tag: String, message: String) {
        val clean = message.replace('\n', ' ').take(300)
        val line = "${timeFormat.format(Date())} [$tag] $clean"
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        // CI/開発時の確認用。URLやトークンは記録しない方針はlogcatでも同じ。
        runCatching { Log.i("MaruTubeDiag", line) }
        runCatching {
            val f = file ?: return
            if (lines.size >= MAX_LINES) {
                // 上限に達したら古い行を切って書き直す (ファイル肥大防止)
                f.writeText(lines.joinToString("\n") + "\n")
            } else {
                f.appendText(line + "\n")
            }
        }
    }

    private val onceKeys = mutableSetOf<String>()

    /** 同じ警告を繰り返し出さないための1セッション1回だけの記録 (0.5.2)。 */
    fun logOnce(key: String, tag: String, message: String) {
        synchronized(this) {
            if (!onceKeys.add(key)) return
        }
        log(tag, message)
    }

    @Synchronized
    fun dump(maxLines: Int = MAX_LINES): String =
        lines.toList().takeLast(maxLines).joinToString("\n")

    @Synchronized
    fun lastLine(): String = lines.peekLast() ?: "(診断ログなし)"

    /** URLはホスト名だけを返す (クエリのトークン類を記録しないため)。 */
    fun hostOf(url: String?): String =
        runCatching { Uri.parse(url).host }.getOrNull() ?: "(不明)"

    fun displayInfo(activity: Activity): String {
        val display = runCatching { activity.display }.getOrNull()
        val bounds = runCatching { activity.windowManager.currentWindowMetrics.bounds }.getOrNull()
        val dm = activity.resources.displayMetrics
        return "displayId=${display?.displayId ?: -1}" +
            " state=${display?.state ?: -1}" +
            " bounds=${bounds?.width() ?: -1}x${bounds?.height() ?: -1}" +
            " densityDpi=${dm.densityDpi} density=${"%.2f".format(dm.density)}"
    }

    /** 「診断をコピー」の全文: 版・端末情報+直近ログ。 */
    fun report(activity: Activity? = null): String = buildString {
        appendLine("まるチューブ 診断報告")
        appendLine("アプリ: ${Versions.app(activity ?: appContext)} / Extractor ${Versions.EXTRACTOR}")
        appendLine(
            "端末: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}" +
                " (SDK ${Build.VERSION.SDK_INT})"
        )
        if (activity != null) {
            appendLine("画面: ${activity.javaClass.simpleName} / ${displayInfo(activity)}")
        }
        appendLine("--- 直近ログ (最大${MAX_LINES}件) ---")
        append(dump())
    }
}

/**
 * 丸画面 (displayId=2, 466x466) への起動オプション。
 * まるチャームで実績のある形: displayIdに加え466x466のboundsと
 * 全画面ウィンドウモード (1=FULLSCREEN、hidden APIのため反射) を明示し、
 * 小さいウィンドウ状態や別タスクの状態を引きずらないようにする。
 */
object RoundLaunch {
    const val ROUND_DISPLAY_ID = 2
    const val ROUND_PX = 466

    fun options(): ActivityOptions {
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(ROUND_DISPLAY_ID)
        options.launchBounds = Rect(0, 0, ROUND_PX, ROUND_PX)
        runCatching {
            val method = ActivityOptions::class.java.getMethod(
                "setLaunchWindowingMode", Int::class.javaPrimitiveType
            )
            method.invoke(options, 1)
        }.onFailure {
            DiagLog.log("round", "setLaunchWindowingMode反射失敗: ${it.javaClass.simpleName}")
        }
        return options
    }
}

/**
 * まるチャーム連携 (0.8): 相手アプリの丸画面を明示Intentで開く。
 * 共有するのは宛名 (パッケージ名+画面名) だけ。コードやデータは混ぜない。
 * 相手が入っていない端末では入口ボタン自体を出さない。
 */
object CharmLink {
    private const val CHARM_PACKAGE = "jp.maruclaude.charm"
    private const val CHARM_ROUND_ACTIVITY = "jp.maruclaude.charm.RoundCharmActivity"

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(CHARM_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** チャーム丸画面を開く。失敗しても再生や履歴には影響させない。 */
    fun open(context: Context) {
        val intent = Intent().apply {
            component = ComponentName(CHARM_PACKAGE, CHARM_ROUND_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        DiagLog.log("link", "チャーム丸画面を開く")
        runCatching { context.startActivity(intent, RoundLaunch.options().toBundle()) }
            .onFailure {
                DiagLog.log("link", "丸画面指定で開けず通常起動 ${it.javaClass.simpleName}")
                runCatching { context.startActivity(intent) }
                    .onFailure { e ->
                        DiagLog.log("link", "チャームを開けなかった ${e.javaClass.simpleName}")
                    }
            }
    }
}
