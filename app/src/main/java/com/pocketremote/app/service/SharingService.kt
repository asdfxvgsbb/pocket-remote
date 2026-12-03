package com.pocketremote.app.service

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.pocketremote.app.MainActivity
import com.pocketremote.app.R
import com.pocketremote.app.rtc.RemoteSession

/**
 * 屏幕采集必须有前台服务（Android 14 起强制要求 mediaProjection 类型）。
 */
class SharingService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            RemoteSession.stop()
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()

        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val modeName = intent?.getStringExtra(EXTRA_MODE)
        val mode = runCatching { RemoteSession.HostMode.valueOf(modeName ?: "") }
            .getOrDefault(RemoteSession.HostMode.CLOUD)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        RemoteSession.startHosting(this, data, mode)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, SharingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("正在共享屏幕")
            .setContentText("对方可以看到并操作这台手机")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "停止共享", stop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "屏幕共享", NotificationManager.IMPORTANCE_LOW).apply {
            description = "远程协助运行时的常驻通知"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "sharing"
        private const val NOTIFICATION_ID = 42
        private const val EXTRA_DATA = "projection_data"
        private const val EXTRA_MODE = "host_mode"
        const val ACTION_STOP = "com.pocketremote.app.STOP_SHARING"

        fun start(context: Context, projectionData: Intent, mode: RemoteSession.HostMode) {
            val intent = Intent(context, SharingService::class.java).apply {
                putExtra(EXTRA_DATA, projectionData)
                putExtra(EXTRA_MODE, mode.name)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
