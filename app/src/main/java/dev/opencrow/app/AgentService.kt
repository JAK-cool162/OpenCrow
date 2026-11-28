package dev.opencrow.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps the process in the foreground while the agent works, so Android doesn't cut
 * its network connection when the user switches apps or turns the screen off.
 * The agent itself runs in the ViewModel; this service only holds the process up.
 */
class AgentService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RELEASE) {
            // "Release" on the notification: turn Keep awake off; stop unless the agent is working.
            setKeepAwake(this, false)
            if (!working) { stopSelf(); return START_NOT_STICKY }
        }
        val idle = intent?.getBooleanExtra(EXTRA_IDLE, false) == true
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: if (idle) "Keeping your phone awake for Linux and long tasks" else "Working…"
        val title = if (idle) "OpenCrow is awake" else "OpenCrow is working"
        ServiceCompat.startForeground(
            this, ONGOING_ID, buildNotification(this, title, text, ongoing = true, releaseAction = keepAwake(this)),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        // Like Termux's wakelock: CPU and Wi-Fi stay on with the screen off, with no time limit,
        // until the work ends or Keep awake is released.
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenCrow:agent")
                .apply { setReferenceCounted(false); acquire() }
        }
        if (wifiLock == null) {
            wifiLock = runCatching {
                @Suppress("DEPRECATION")
                (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                    .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "OpenCrow:agent")
                    .apply { setReferenceCounted(false); acquire() }
            }.getOrNull()
        }
        return if (keepAwake(this)) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "agent"
        private const val ONGOING_ID = 1
        private const val DONE_ID = 2
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_IDLE = "idle"
        private const val ACTION_RELEASE = "dev.opencrow.RELEASE_WAKELOCK"
        @Volatile private var working = false

        fun keepAwake(ctx: Context) = ctx.getSharedPreferences("ui", 0).getBoolean("keepAwake", false)

        /** Keep awake (Termux-style wakelock): stays on between tasks until released. */
        fun setKeepAwake(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences("ui", 0).edit().putBoolean("keepAwake", on).apply()
            if (on) runCatching { ctx.startForegroundService(Intent(ctx, AgentService::class.java).putExtra(EXTRA_IDLE, !working)) }
            else if (!working) ctx.stopService(Intent(ctx, AgentService::class.java))
        }

        fun start(ctx: Context, text: String) {
            working = true
            runCatching {
                ctx.startForegroundService(Intent(ctx, AgentService::class.java).putExtra(EXTRA_TEXT, text))
            }
        }

        fun stop(ctx: Context) {
            working = false
            if (keepAwake(ctx)) runCatching { ctx.startForegroundService(Intent(ctx, AgentService::class.java).putExtra(EXTRA_IDLE, true)) }
            else ctx.stopService(Intent(ctx, AgentService::class.java))
        }

        /** "Task finished" notification, posted only when the app isn't on screen. */
        fun notifyDone(ctx: Context, title: String, text: String) {
            if (!Permissions.granted(ctx, Perm.Notifications)) return
            runCatching { NotificationManagerCompat.from(ctx).notify(DONE_ID, buildNotification(ctx, title, text, ongoing = false)) }
        }

        private fun buildNotification(ctx: Context, title: String, text: String, ongoing: Boolean, releaseAction: Boolean = false): android.app.Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Agent activity", NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(text.take(200))
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .setAutoCancel(!ongoing)
                .apply {
                    if (releaseAction) addAction(0, "Release wakelock", PendingIntent.getService(
                        ctx, 1, Intent(ctx, AgentService::class.java).setAction(ACTION_RELEASE),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ))
                }
                .build()
        }
    }
}
