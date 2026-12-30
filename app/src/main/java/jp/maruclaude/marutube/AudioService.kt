package jp.maruclaude.marutube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Musicモード (音声のみ) の画面OFF継続用フォアグラウンドサービス (0.5)。
 * プレイヤー本体はPlayerActivityが持ち、ここは通知と生存保証だけを担う。
 * 通知の「停止」でプレイヤーへ停止要求を送る (onStopRequest)。
 */
class AudioService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                DiagLog.log("music", "通知から停止要求")
                onStopRequest?.invoke()
                stopSelf()
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "まるチューブ"
                startForegroundWith(title)
                DiagLog.log("music", "フォアグラウンドサービス開始")
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWith(title: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "音声再生", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AudioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openIntent = PendingIntent.getActivity(
            this, 2,
            Intent(this, PlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText("音声のみ再生中")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause, "停止", stopIntent
                ).build()
            )
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        DiagLog.log("music", "フォアグラウンドサービス終了")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "audio_playback"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "jp.maruclaude.marutube.STOP_AUDIO"
        const val EXTRA_TITLE = "title"

        /** PlayerActivityが登録する停止コールバック。 */
        var onStopRequest: (() -> Unit)? = null

        fun start(context: Context, title: String) {
            runCatching {
                context.startForegroundService(
                    Intent(context, AudioService::class.java)
                        .putExtra(EXTRA_TITLE, title)
                )
            }.onFailure {
                DiagLog.log("music", "サービス開始失敗 ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AudioService::class.java)) }
        }
    }
}
