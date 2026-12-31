package jp.maruclaude.marutube

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

object Ui {
    val BG: Int = Color.rgb(8, 8, 12)
    val SURFACE: Int = Color.rgb(28, 28, 36)
    val ACCENT: Int = Color.rgb(255, 82, 82)
    val TEXT: Int = Color.WHITE
    val MUTED: Int = Color.rgb(170, 170, 180)

    fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics
        ).toInt()

    fun roundedBg(color: Int, radiusDp: Float, context: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(context, radiusDp).toFloat()
        }

    fun circleBg(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

    fun label(
        context: Context,
        text: String,
        sizeSp: Float,
        color: Int = TEXT,
        bold: Boolean = false,
    ): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun button(context: Context, text: String, accent: Boolean = false): Button =
        Button(context).apply {
            this.text = text
            isAllCaps = false
            setTextColor(TEXT)
            background = roundedBg(if (accent) ACCENT else SURFACE, 24f, context)
            gravity = Gravity.CENTER
            minHeight = dp(context, 48f)
        }

    /**
     * ウィンドウ属性の準備 (setContentView前でも安全なものだけ)。
     * 上部の暗い帯 (表示バーの名残) 対策: バーを透明にし、コントラスト用の
     * 暗幕 (scrim) を無効化する。
     *
     * 0.5ではここで layoutInDisplayCutoutMode=SHORT_EDGES と
     * setDecorFitsSystemWindows(false) も指定していたが、丸画面プレイヤーの
     * boundsが466x466でなく552x1188になる不具合が出たため、レイアウトに
     * 影響する指定は0.5.1で外した (暗い帯対策の本体はscrim無効化)。
     */
    fun prepareWindow(activity: Activity) {
        runCatching {
            val window = activity.window
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    /**
     * 丸画面 (displayId=2) ではウィンドウを466x466に明示する (0.5.1)。
     * 別displayで開いていたタスクを引きずるとboundsが崩れることがあるため、
     * onCreate/onResume/構成変更のたびに寄せ直す。メイン画面では何もしない。
     */
    fun forceRoundWindow(activity: Activity) {
        runCatching {
            val displayId = activity.display?.displayId ?: return
            if (displayId != RoundLaunch.ROUND_DISPLAY_ID) return
            val window = activity.window
            val attrs = window.attributes
            if (attrs.width != RoundLaunch.ROUND_PX || attrs.height != RoundLaunch.ROUND_PX) {
                attrs.width = RoundLaunch.ROUND_PX
                attrs.height = RoundLaunch.ROUND_PX
                window.attributes = attrs
                DiagLog.log("round", "ウィンドウを466x466に明示 ${DiagLog.displayInfo(activity)}")
            }
        }
    }

    /**
     * 丸画面用: ステータスバー等を消して全画面にする。
     * 注意: setContentView前に window.insetsController を触ると
     * DecorView未生成でNPEになる (0.2の再生クラッシュ原因)。
     * 呼び出し側はsetContentView後に呼ぶこと。ここでも例外は握って落とさない。
     */
    fun fullscreen(activity: Activity) {
        prepareWindow(activity)
        runCatching {
            activity.window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    /** 長押しで選択・コピーできるラベルにする。 */
    fun selectable(view: TextView): TextView = view.apply { setTextIsSelectable(true) }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "コピーしました", Toast.LENGTH_SHORT).show()
    }

    /** コピー用エラー報告: 版・画面情報・発生操作・例外チェーンを含む。 */
    fun errorReport(activity: Activity, operation: String, summary: String, detail: String? = null): String =
        buildString {
            appendLine("まるチューブ エラー報告")
            appendLine(diagnostics(activity))
            appendLine("操作: $operation")
            appendLine("エラー: $summary")
            if (!detail.isNullOrBlank() && detail != summary) {
                appendLine("詳細:")
                append(detail)
                appendLine()
            }
            appendLine("--- 直近の診断ログ ---")
            append(DiagLog.dump(60))
        }

    /** 診断表示 (短く): アプリ版 / Extractor版 / displayId / 画面サイズ / density */
    fun diagnostics(activity: Activity): String =
        "まるチューブ ${Versions.app(activity)} / Extractor ${Versions.EXTRACTOR} / " +
            DiagLog.displayInfo(activity)

    /**
     * 小さな診断行 (プレイヤー/丸画面用)。タップで診断報告全文をコピーする。
     * 表示は要点だけ、コピーには直近ログ全文が入る。
     */
    fun diagLine(activity: Activity): TextView =
        label(activity, diagnostics(activity) + " (タップで診断コピー)", 10f, MUTED).apply {
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, android.graphics.Color.BLACK)
            setOnClickListener {
                copyToClipboard(activity, "まるチューブ 診断報告", DiagLog.report(activity))
            }
        }
}
