package jp.maruclaude.marutube

import android.app.Application

class MaruTubeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        YouTubeRepository.init()
    }
}
