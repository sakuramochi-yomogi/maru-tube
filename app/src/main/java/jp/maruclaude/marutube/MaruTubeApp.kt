package jp.maruclaude.marutube

import android.app.Application

class MaruTubeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        YouTubeRepository.init()
    }
}
