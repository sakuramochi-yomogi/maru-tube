package jp.maruclaude.marutube

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * 音量キーの長押し割り当て (0.5)。
 * 短押し=音量調整 (従来通り)、長押し (600ms) = 画面ごとの機能。
 * キーイベントが実機で届くか診断ログに必ず残す。
 * dispatchKeyEvent から呼ぶ。音量キー以外はfalseを返して通常処理へ。
 */
class VolumeLongPress(
    private val activity: Activity,
    private val onLongUp: () -> Unit,
    private val onLongDown: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var pendingKey: Int = -1
    private var longFired = false
    private val longRunnable = Runnable {
        longFired = true
        DiagLog.log(
            "key",
            "音量${if (pendingKey == KeyEvent.KEYCODE_VOLUME_UP) "上" else "下"}長押し発火" +
                " screen=${activity.javaClass.simpleName}"
        )
        if (pendingKey == KeyEvent.KEYCODE_VOLUME_UP) onLongUp() else onLongDown()
    }

    fun dispatch(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN
        ) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                DiagLog.log(
                    "key",
                    "音量${if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "上" else "下"}" +
                        " DOWN repeat=${event.repeatCount}" +
                        " screen=${activity.javaClass.simpleName}"
                )
                if (event.repeatCount == 0) {
                    pendingKey = event.keyCode
                    longFired = false
                    handler.removeCallbacks(longRunnable)
                    handler.postDelayed(longRunnable, LONG_PRESS_MS)
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                handler.removeCallbacks(longRunnable)
                DiagLog.log(
                    "key",
                    "音量${if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "上" else "下"}" +
                        " UP longFired=$longFired screen=${activity.javaClass.simpleName}"
                )
                if (!longFired && pendingKey == event.keyCode) {
                    adjustVolume(event.keyCode)
                }
                pendingKey = -1
                longFired = false
                return true
            }
        }
        return true
    }

    private fun adjustVolume(keyCode: Int) {
        val audio = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                AudioManager.ADJUST_RAISE
            } else {
                AudioManager.ADJUST_LOWER
            },
            AudioManager.FLAG_SHOW_UI,
        )
    }

    companion object {
        const val LONG_PRESS_MS = 600L
    }
}
