package dev.opencrow.app

import android.content.Context
import android.graphics.Bitmap
import dev.opencrow.agent.EncodedImage
import dev.opencrow.agent.ScreenController
import dev.opencrow.agent.ScreenTools
import dev.opencrow.agent.VncClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The Linux environment's virtual screen: Xvfb (an invisible X display), a window manager
 * (Openbox, or XFCE if the user installed it) and x11vnc on localhost, shown by the app's
 * Screen mode and used by the agent's screen tool. Nothing runs until one of them asks; it
 * stops after [IDLE_MS] without use.
 */
class DisplayManager(
    ctx: Context,
    private val linux: LinuxEnv,
    private val project: () -> File,
    private val storage: () -> File?,
    private val onStatus: (String?) -> Unit = {},
) : ScreenController {
    private val prefs = ctx.getSharedPreferences("screen", Context.MODE_PRIVATE)
    @Volatile private var process: Process? = null
    @Volatile var client: VncClient? = null; private set
    @Volatile var lastUse = 0L; private set
    private val input = Executors.newSingleThreadExecutor()

    var resolution: String
        get() = prefs.getString("resolution", "1280x720") ?: "1280x720"
        set(v) { prefs.edit().putString("resolution", v).apply(); stop() }

    /** "openbox" (light, default) or "xfce" (only if the user installed it). */
    var desktop: String
        get() = prefs.getString("desktop", "openbox") ?: "openbox"
        set(v) { prefs.edit().putString("desktop", v).apply(); stop() }

    val xfceInstalled: Boolean get() = File(linux.rootfs, "usr/bin/xfce4-session").exists()
    val running: Boolean get() = process?.isAlive == true && client?.connected == true

    fun touch() { lastUse = System.currentTimeMillis() }

    @Synchronized
    override fun start(): String? {
        touch()
        if (running) return null
        stop()
        if (!linux.installed) return "Linux isn't installed (Settings > Misc > Linux environment)"
        if (listOf("usr/bin/Xvfb", "usr/bin/x11vnc", "usr/bin/openbox").any { !File(linux.rootfs, it).exists() }) {
            onStatus("Installing the screen (about 15 MB, once)…")
            val r = linux.run(project(), storage(), "apk add -q xvfb x11vnc openbox xterm font-dejavu xsetroot 2>&1 | tail -5", 900)
            if (!File(linux.rootfs, "usr/bin/x11vnc").exists()) { onStatus(null); return "couldn't install the screen: ${r.text.take(300)}" }
        }
        onStatus("Starting the screen…")
        val (w, h) = resolution.split('x').map { it.toInt() }
        val xfce = desktop == "xfce" && xfceInstalled
        val p = linux.start(project(), storage(), session(w, h, xfce))
        // Keep proot's own output from filling its pipes.
        thread(isDaemon = true) { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }
        thread(isDaemon = true) { runCatching { p.errorStream.copyTo(java.io.OutputStream.nullOutputStream()) } }
        process = p
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && p.isAlive) {
            val c = VncClient(port = PORT)
            if (runCatching { c.connect(2_000) }.isSuccess) { client = c; onStatus(null); touch(); return null }
            Thread.sleep(300)
        }
        val log = runCatching {
            "x11vnc: " + File(linux.rootfs, "tmp/oc-vnc.log").readText().lines().filter { it.isNotBlank() && !it.contains("xkbcomp") && !it.startsWith(">") }.takeLast(12).joinToString("\n")
        }.getOrDefault("")
        stop(); onStatus(null)
        return "the screen didn't start" + if (log.isBlank()) "" else ":\n$log"
    }

    @Synchronized
    override fun stop() {
        client?.close(); client = null
        process?.destroy(); process = null
    }

    /** Stops the screen when nobody has used it for a while (the viewer keeps it alive while open). */
    fun stopIfIdle(viewerOpen: Boolean) {
        if (viewerOpen) { touch(); return }
        if (process != null && System.currentTimeMillis() - lastUse > IDLE_MS) stop()
    }

    /** XFCE's log when it failed to start (it fell back to Openbox), else null. */
    fun desktopProblem(): String? = runCatching {
        val log = File(linux.rootfs, "tmp/oc-desktop.log").takeIf { it.exists() }?.readText() ?: return null
        if (!log.contains("desktop exited")) null
        else log.lines().filter { it.isNotBlank() && !it.contains("xkbcomp") && !it.startsWith(">") }.takeLast(8).joinToString("\n")
    }.getOrNull()

    override fun size(): Pair<Int, Int>? = client?.takeIf { it.connected }?.let { it.width to it.height }

    override fun launch(command: String): String? {
        start()?.let { return it }
        touch()
        // The session reads commands from this FIFO and runs them in the background.
        val fifo = File(linux.rootfs, "tmp/.oc-launch")
        val t = thread { runCatching { fifo.appendText(command.replace('\n', ' ') + "\n") } }
        t.join(5_000)
        return if (t.isAlive) "the screen session isn't reading commands" else null
    }

    override fun screenshot(): EncodedImage? {
        touch()
        val c = client ?: return null
        val (w, h, px) = c.snapshot()
        if (w == 0) return null
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        return EncodedImage("image/jpeg", out.toByteArray(), w, h)
    }

    override fun click(x: Int, y: Int, button: Int, count: Int) { touch(); client?.click(x, y, button, count) }
    override fun drag(x1: Int, y1: Int, x2: Int, y2: Int) { touch(); client?.drag(x1, y1, x2, y2) }
    override fun move(x: Int, y: Int) { touch(); client?.pointer(x, y, 0) }
    override fun scroll(x: Int, y: Int, amount: Int) { touch(); client?.scroll(x, y, amount) }
    override fun type(text: String) { touch(); client?.type(text) }
    override fun key(combo: String): String? {
        touch()
        val keys = ScreenTools.combo(combo) ?: return "unknown key '$combo'"
        client?.combo(keys)
        return null
    }

    /** From the viewer: input goes over the socket off the main thread, in order. */
    fun post(block: (VncClient) -> Unit) {
        touch()
        val c = client ?: return
        input.execute { runCatching { block(c) } }
    }

    private fun session(w: Int, h: Int, xfce: Boolean): String {
        val d = '$'
        // XFCE needs D-Bus (with a machine id) and a runtime dir; if it exits, fall back to Openbox
        // and leave its log where the Screen can show it.
        val desktopCmd = if (xfce) {
            "( dbus-uuidgen --ensure 2>/dev/null; mkdir -p /tmp/runtime-root; chmod 700 /tmp/runtime-root; " +
                "export XDG_RUNTIME_DIR=/tmp/runtime-root; dbus-launch --exit-with-session startxfce4 >/tmp/oc-desktop.log 2>&1; " +
                "echo \"desktop exited (code ${d}?)\" >>/tmp/oc-desktop.log; openbox >>/tmp/oc-openbox.log 2>&1 )"
        } else "( rm -f /tmp/oc-desktop.log; openbox >/tmp/oc-openbox.log 2>&1 )"
        return """
            rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 /tmp/.oc-launch; mkdir -p /tmp/.X11-unix; mkfifo /tmp/.oc-launch
            Xvfb :1 -screen 0 ${w}x${h}x24 -nolisten tcp -ac >/tmp/oc-xvfb.log 2>&1 &
            export DISPLAY=:1
            i=0; while [ ! -e /tmp/.X11-unix/X1 ] && [ ${d}i -lt 100 ]; do sleep 0.1; i=${d}((i+1)); done
            xsetroot -solid '#1e2228' 2>/dev/null
            $desktopCmd &
            x11vnc -display :1 -localhost -rfbport $PORT -forever -shared -nopw -noshm -noxdamage >/tmp/oc-vnc.log 2>&1 &
            while true; do if read -r cmd < /tmp/.oc-launch; then (cd /workspace && sh -c "${d}cmd") >>/tmp/oc-launch.log 2>&1 & fi; done
        """.trimIndent()
    }

    companion object {
        const val PORT = 5901
        const val IDLE_MS = 10 * 60_000L
    }
}
