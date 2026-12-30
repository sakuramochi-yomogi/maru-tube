package jp.maruclaude.marutube

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.TextView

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

    /** 丸画面用: ステータスバー等を消して全画面にする。 */
    fun fullscreen(activity: Activity) {
        activity.window.insetsController?.let { controller ->
            controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            controller.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        @Suppress("DEPRECATION")
        activity.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    /** 診断表示 (短く): アプリ版 / Extractor版 / displayId / 画面サイズ */
    fun diagnostics(activity: Activity): String {
        val display = activity.display
        val bounds = activity.windowManager.currentWindowMetrics.bounds
        return "まるチューブ ${Versions.APP} / Extractor ${Versions.EXTRACTOR}" +
            " / displayId=${display?.displayId ?: -1}" +
            " / ${bounds.width()}x${bounds.height()}"
    }
}
