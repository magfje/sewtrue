package app.sewtrue

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.sewtrue.print.KeepAwake

/**
 * Starts [PrintKeepAwakeService] while a job is being sent, so the phone neither sleeps nor freezes the app and
 * the Wi-Fi stays fully awake. Without it, locking the screen mid-print drops the connection and the printer
 * abandons the job halfway.
 */
class AndroidKeepAwake(context: Context) : KeepAwake {
    private val app = context.applicationContext

    override fun start(title: String, text: String) {
        val intent = Intent(app, PrintKeepAwakeService::class.java)
            .putExtra(PrintKeepAwakeService.EXTRA_TITLE, title)
            .putExtra(PrintKeepAwakeService.EXTRA_TEXT, text)
        runCatching { ContextCompat.startForegroundService(app, intent) }
    }

    override fun stop() {
        runCatching { app.stopService(Intent(app, PrintKeepAwakeService::class.java)) }
    }
}

class PrintKeepAwakeService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.app_name)
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: ""
        val started = runCatching {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(title, text),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        }.isSuccess
        if (wakeLock == null) {
            // Safety net: released in onDestroy, and in any case after an hour.
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SewTrue:printing")
                .apply { setReferenceCounted(false); acquire(60 * 60_000L) }
        }
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SewTrue:printing")
                .apply { setReferenceCounted(false); runCatching { acquire() } }
        }
        if (!started) {
            // Not allowed to run in the foreground right now; the locks still help while the screen is on.
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        wifiLock = null
        super.onDestroy()
    }

    private fun notification(title: String, text: String): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW))
        }
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            android.app.PendingIntent.getActivity(this, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setProgress(0, 0, true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        private const val CHANNEL = "printing"
        private const val NOTIFICATION_ID = 42
    }
}
