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
 * 画面OFF/フリップ閉じでも音声再生を継続するためのフォアグラウンド
 * サービス (0.5 Musicモード用、0.5.1で動画モードにも統合)。
 * プレイヤー本体はPlayerActivityが持ち、ここは通知と生存保証だけを担う。
 * 通知の「停止」でプレイヤーへ停止要求を送る (onStopRequest)。
 * 二重起動しないよう、開始済みなら通知の更新だけ行う。
 * 0.9: 通知にMediaSessionを結び付け (MediaStyle)、外部操作の対象として
 * システム・まるチャームから見えるようにする。一時停止中もサービスは
 * 止めず通知だけ書き換える (止めると音声での再開ができなくなるため)。
 */
class AudioService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                DiagLog.log("music", "通知から停止要求")
                // 0.9.5: 所有画面のコールバックが無い場合もセッションを
                // 直接止める (通知の停止が効かない経路を無くす)
                val callback = onStopRequest
                if (callback != null) callback.invoke()
                else PlayerActivity.stopFromBar("通知")
                stopSelf()
            }
            ACTION_PAUSE -> {
                DiagLog.log("music", "通知から一時停止要求")
                PlayerActivity.pauseFromBar("通知")
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: "まるチューブ"
                val artist = intent?.getStringExtra(EXTRA_ARTIST)
                val playing = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
                startForegroundWith(title, artist, playing)
                if (!running) {
                    running = true
                    DiagLog.log("music", "フォアグラウンドサービス開始")
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    private fun startForegroundWith(
        title: String,
        artist: String? = null,
        playing: Boolean = true,
    ) {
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
        // 0.9.5: 通知タップは再生中プレイヤーを引き継いで開く。
        // 以前はextras無しのPlayerActivity起動で、画面が消えていると
        // 空のプレイヤーが開いて止められなかった。取れない場合は
        // メイン画面 (再生中バー付き) を開く。
        val openTarget = PlayerActivity.openNowPlayingIntent(this)
            ?: Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val openIntent = PendingIntent.getActivity(
            this, 2, openTarget,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this, 4,
            Intent(this, AudioService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(
                artist?.takeIf { it.isNotBlank() }
                    ?: if (playing) "再生中 (画面OFFでも音声継続)" else "一時停止中"
            )
            .setSubText(if (playing) "再生中" else "一時停止中")
            .setSmallIcon(
                if (playing) android.R.drawable.ic_media_play
                else android.R.drawable.ic_media_pause
            )
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause, "一時停止", pauseIntent
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause, "停止", stopIntent
                ).build()
            )
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        // MediaSessionと結び付け、システムのメディア操作対象にする (0.9)
        TubeMediaSession.token()?.let { token ->
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(token)
                    .setShowActionsInCompactView(0, 1)
            )
        }
        val notification = builder.build()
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
        if (instance === this) instance = null
        running = false
        DiagLog.log("music", "フォアグラウンドサービス終了")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "audio_playback"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "jp.maruclaude.marutube.STOP_AUDIO"
        const val ACTION_PAUSE = "jp.maruclaude.marutube.PAUSE_AUDIO"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_PLAYING = "playing"

        /** 通知だけ書き換えるための自インスタンス (裏からの再開始を避ける)。 */
        private var instance: AudioService? = null

        /** PlayerActivityが登録する停止コールバック。 */
        var onStopRequest: (() -> Unit)? = null

        /** 開始済みかどうか (二重起動防止)。プロセス内だけの状態。 */
        @Volatile
        var running: Boolean = false
            private set

        fun start(
            context: Context,
            title: String,
            artist: String? = null,
            playing: Boolean = true,
        ) {
            // 通知許可が無いと通知は見えないが、サービス自体は動く。切り分け用に記録。
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                DiagLog.logOnce(
                    "notif-permission", "music",
                    "通知許可なし (通知は表示されないが音声継続は有効。メイン画面から許可できる)"
                )
            }
            runCatching {
                context.startForegroundService(
                    Intent(context, AudioService::class.java)
                        .putExtra(EXTRA_TITLE, title)
                        .putExtra(EXTRA_ARTIST, artist)
                        .putExtra(EXTRA_PLAYING, playing)
                )
                if (running) DiagLog.log("music", "サービス開始済みのため通知だけ更新")
            }.onFailure {
                DiagLog.log("music", "サービス開始失敗 ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        /**
         * 開始済みサービスの通知だけ書き換える (0.9)。
         * 裏再生中の一時停止/再開で使う。startForegroundServiceを
         * 裏から呼び直すとOSに止められることがあるため、直接更新する。
         */
        fun update(title: String, artist: String?, playing: Boolean) {
            val service = instance ?: return
            runCatching { service.startForegroundWith(title, artist, playing) }
                .onFailure {
                    DiagLog.log("music", "通知更新失敗 ${it.javaClass.simpleName}: ${it.message}")
                }
        }

        fun stop(context: Context) {
            if (!running) return
            runCatching { context.stopService(Intent(context, AudioService::class.java)) }
        }

        /** 所有画面が無い停止経路用 (0.9.5)。 */
        fun stopSelfIfRunning() {
            runCatching { instance?.stopSelf() }
        }
    }
}
