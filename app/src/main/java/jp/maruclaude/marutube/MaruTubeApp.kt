package jp.maruclaude.marutube

import android.app.Application
import android.os.SystemClock

class MaruTubeApp : Application() {
    companion object {
        /** プロセス起動時刻 (elapsedRealtime)。復元判別の診断用 (0.9.3)。 */
        var startedAtElapsedMs: Long = 0L
    }

    override fun onCreate() {
        super.onCreate()
        startedAtElapsedMs = SystemClock.elapsedRealtime()
        DiagLog.init(this)
        CrashLog.install(this)
        DiagLog.log("app", "起動 v${Versions.app(this)} / Extractor ${Versions.EXTRACTOR}")
        YouTubeRepository.init()
    }
}
