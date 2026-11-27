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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Working…"
        val notification = buildNotification(this, "OpenCrow is working", text, ongoing = true)
        ServiceCompat.startForeground(
            this, ONGOING_ID, notification,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenCrow:agent")
                .apply { acquire(60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "agent"
        private const val ONGOING_ID = 1
        private const val DONE_ID = 2
        private const val EXTRA_TEXT = "text"

        fun start(ctx: Context, text: String) {
            runCatching {
                ctx.startForegroundService(Intent(ctx, AgentService::class.java).putExtra(EXTRA_TEXT, text))
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AgentService::class.java))
        }

        /** "Task finished" notification, posted only when the app isn't on screen. */
        fun notifyDone(ctx: Context, title: String, text: String) {
            if (!Permissions.granted(ctx, Perm.Notifications)) return
            runCatching { NotificationManagerCompat.from(ctx).notify(DONE_ID, buildNotification(ctx, title, text, ongoing = false)) }
        }

        private fun buildNotification(ctx: Context, title: String, text: String, ongoing: Boolean): android.app.Notification {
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
                .build()
        }
    }
}
