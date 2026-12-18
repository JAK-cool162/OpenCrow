package dev.opencrow.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val versionCode: Int, val name: String, val apkUrl: String, val notes: String)

/**
 * In-app updates from this repository's GitHub Releases. CI publishes every build as a
 * release tagged `build-<versionCode>`. The app is always signed with the same key, so
 * an update installs over the old version and keeps the API key and chats.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/JAK-cool162/OpenCrow/releases/latest"

    fun currentVersionCode(ctx: Context): Int {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
    }

    fun currentVersionName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /** Latest published release, or null if there is none. Blocking. */
    fun latest(): Release? {
        val conn = (URL(LATEST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "OpenCrow-updater")
        }
        try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) error("GitHub answered HTTP ${conn.responseCode}")
            val json = Json.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }).jsonObject
            val tag = json["tag_name"]?.jsonPrimitive?.contentOrNull ?: return null
            val code = tag.removePrefix("build-").toIntOrNull() ?: return null
            val apk = json["assets"]?.jsonArray
                ?.map { it.jsonObject }
                ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true }
                ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull ?: return null
            return Release(
                versionCode = code,
                name = json["name"]?.jsonPrimitive?.contentOrNull ?: tag,
                apkUrl = apk,
                notes = json["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Every published build newer than [current], newest first, with its notes, so the app can
     * show everything a pending update contains (not just the last change). Blocking.
     */
    fun newerThan(current: Int): List<Release> {
        val conn = (URL("https://api.github.com/repos/JAK-cool162/OpenCrow/releases?per_page=30").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "OpenCrow-updater")
        }
        try {
            if (conn.responseCode !in 200..299) return emptyList()
            return Json.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }).jsonArray.mapNotNull { el ->
                val o = el.jsonObject
                val code = o["tag_name"]?.jsonPrimitive?.contentOrNull?.removePrefix("build-")?.toIntOrNull() ?: return@mapNotNull null
                if (code <= current) return@mapNotNull null
                val apk = o["assets"]?.jsonArray?.map { it.jsonObject }
                    ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true }
                    ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                Release(code, o["name"]?.jsonPrimitive?.contentOrNull ?: "build-$code", apk, o["body"]?.jsonPrimitive?.contentOrNull.orEmpty())
            }.sortedByDescending { it.versionCode }
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads the APK to the cache folder, reporting progress 0..1. Blocking. */
    fun download(ctx: Context, release: Release, onProgress: (Float) -> Unit): File {
        val out = File(ctx.cacheDir, "update.apk")
        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OpenCrow-updater")
        }
        try {
            if (conn.responseCode !in 200..299) error("Download failed: HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    /** Hands the APK to Android's installer. The system shows its own confirmation. */
    fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
            session.commit(pending.intentSender)
        }
    }
}

/** Receives installer status; shows the system confirmation screen when Android asks for it. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
