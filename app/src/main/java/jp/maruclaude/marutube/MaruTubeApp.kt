package jp.maruclaude.marutube

import android.app.Application

class MaruTubeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        CrashLog.install(this)
        DiagLog.log("app", "起動 v${Versions.app(this)} / Extractor ${Versions.EXTRACTOR}")
        YouTubeRepository.init()
    }
}
