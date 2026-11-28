package dev.opencrow.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/** One permission row on the setup and settings screens. */
enum class Perm(val title: String, val why: String, val required: Boolean) {
    Storage("Files and USB drives", "Lets the agent read and write your phone storage and flash drives.", false),
    Notifications("Notifications", "Shows progress while the agent works in the background.", false),
    Install("Install updates", "Lets OpenCrow update itself. Your key and chats are kept.", false),
    Battery("Run in background", "Stops the phone from cutting the connection mid-task.", false),
    Overlay("Record in the background", "Lets the agent record videos while you use other apps (a small preview in the corner).", false),
}

object Permissions {
    fun granted(ctx: Context, p: Perm): Boolean = when (p) {
        Perm.Storage -> if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        Perm.Notifications -> Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        Perm.Install -> ctx.packageManager.canRequestPackageInstalls()
        Perm.Battery -> (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
        Perm.Overlay -> Settings.canDrawOverlays(ctx)
    }

    /** Opens the system screen or dialog that grants [p]. Status is re-read when the app resumes. */
    fun request(activity: Activity, p: Perm) {
        val pkg = Uri.parse("package:${activity.packageName}")
        runCatching {
            when (p) {
                Perm.Storage -> if (Build.VERSION.SDK_INT >= 30) {
                    runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)) }
                        .onFailure { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                } else {
                    ActivityCompat.requestPermissions(
                        activity,
                        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1,
                    )
                }
                Perm.Notifications -> if (Build.VERSION.SDK_INT >= 33) {
                    ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                }
                Perm.Install -> activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg))
                Perm.Battery -> activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
                Perm.Overlay -> activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
            }
        }.onFailure {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
    }
}
