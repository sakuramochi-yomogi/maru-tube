package jp.maruclaude.marutube

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * 音量キーの長押し割り当て (0.5、0.5.1で音量暴れ対策)。
 * 短押し=音量調整1段階 (離したときに確定)、長押し (600ms) = 画面ごとの機能。
 *
 * 0.5実機では長押し中に音量も変わり続けた。dispatchで消費していても
 * システム側や他アプリのキー処理で音量が動く可能性があるため、
 * 押し始めの音量を記録し、長押しが発火したらその値へ戻す。
 * 短押しも押し始めの値から±1段階だけを明示的に設定する。
 * 診断ログはDOWN (repeat=0) / UP / 長押し発火だけ (repeatは記録しない)。
 */
class VolumeLongPress(
    private val activity: Activity,
    private val onLongUp: () -> Unit,
    private val onLongDown: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var pendingKey: Int = -1
    private var longFired = false
    /** 押し始めの音量。長押し時はこの値へ戻し、短押しはここから±1する。 */
    private var volumeAtDown: Int = -1
    private val longRunnable = Runnable {
        longFired = true
        restoreVolume()
        DiagLog.log(
            "key",
            "音量${if (pendingKey == KeyEvent.KEYCODE_VOLUME_UP) "上" else "下"}長押し発火" +
                " screen=${activity.javaClass.simpleName} 音量は押し始めへ戻した"
        )
        if (pendingKey == KeyEvent.KEYCODE_VOLUME_UP) onLongUp() else onLongDown()
    }

    fun dispatch(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN
        ) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    DiagLog.log(
                        "key",
                        "音量${if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "上" else "下"}" +
                            " DOWN screen=${activity.javaClass.simpleName}"
                    )
                    pendingKey = event.keyCode
                    longFired = false
                    volumeAtDown = currentVolume()
                    handler.removeCallbacks(longRunnable)
                    handler.postDelayed(longRunnable, LONG_PRESS_MS)
                }
                // repeat中も消費して、システムの連続音量変更を止める
                return true
            }
            KeyEvent.ACTION_UP -> {
                handler.removeCallbacks(longRunnable)
                DiagLog.log(
                    "key",
                    "音量${if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "上" else "下"}" +
                        " UP longFired=$longFired screen=${activity.javaClass.simpleName}"
                )
                if (pendingKey == event.keyCode) {
                    if (longFired) {
                        // 長押し確定後に動いた分も戻す
                        restoreVolume()
                    } else {
                        adjustVolumeOneStep(event.keyCode)
                    }
                }
                pendingKey = -1
                longFired = false
                volumeAtDown = -1
                return true
            }
        }
        return true
    }

    private fun audioManager(): AudioManager? =
        activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private fun currentVolume(): Int =
        runCatching {
            audioManager()?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        }.getOrDefault(-1)

    /** 長押し中に他経路で変わった音量を、押し始めの値へ戻す。 */
    private fun restoreVolume() {
        val base = volumeAtDown
        if (base < 0) return
        val audio = audioManager() ?: return
        runCatching {
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != base) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, base, 0)
            }
        }
    }

    /** 短押し確定時: 押し始めから1段階だけ変える (音量UI表示付き)。 */
    private fun adjustVolumeOneStep(keyCode: Int) {
        val audio = audioManager() ?: return
        runCatching {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val base = if (volumeAtDown >= 0) volumeAtDown
            else audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val target = (base + if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
                .coerceIn(0, max)
            audio.setStreamVolume(
                AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI
            )
        }
    }

    companion object {
        const val LONG_PRESS_MS = 600L
    }
}
