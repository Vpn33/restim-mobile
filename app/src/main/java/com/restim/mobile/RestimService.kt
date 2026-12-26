package com.restim.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.restim.mobile.engine.ConnectionMode

/**
 * 输出期间的前台 Service：
 * - 保持进程处于前台，避免切后台/锁屏后被系统冻结或回收
 * - 持有 PARTIAL_WAKE_LOCK 与 WifiLock，保证引擎线程和 WiFi/蓝牙数据链路持续运行
 */
class RestimService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        Log.i(TAG, "service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "stop action received")
            (application as? RestimApplication)?.engine?.stop()
            return START_NOT_STICKY
        }
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        acquireLocks()
        Log.i(TAG, "foreground started")
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseLocks()
        Log.i(TAG, "service destroyed")
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.service_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, RestimService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.service_title))
            .setContentText(getString(R.string.service_text))
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.stop),
                    stopPendingIntent,
                ).build(),
            )
            .build()
    }

    private fun acquireLocks() {
        if (wakeLock?.isHeld != true) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val lock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "restim:output")
                lock?.setReferenceCounted(false)
                lock?.acquire()
                wakeLock = lock
            } catch (e: Exception) {
                Log.w(TAG, "failed to acquire wake lock: ${e.message}")
            }
        }
        val engine = (application as? RestimApplication)?.engine
        val needWifi = engine == null || engine.connectionMode == ConnectionMode.WIFI
        if (needWifi && wifiLock?.isHeld != true) {
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val lock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "restim:wifi")
                lock?.setReferenceCounted(false)
                lock?.acquire()
                wifiLock = lock
            } catch (e: Exception) {
                Log.w(TAG, "failed to acquire wifi lock: ${e.message}")
            }
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    companion object {
        private const val TAG = "RestimService"
        private const val CHANNEL_ID = "restim_output"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.restim.mobile.action.STOP_OUTPUT"

        /** 在应用处于前台时调用（如点击“开始”）。 */
        fun start(context: Context) {
            try {
                val intent = Intent(context, RestimService::class.java)
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "failed to start service: ${e.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, RestimService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
