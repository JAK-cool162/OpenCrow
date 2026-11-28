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
    private val ctx: Context,
    private val linux: LinuxEnv,
    private val project: () -> File,
    private val storage: () -> File?,
    private val onStatus: (String?) -> Unit = {},
) : ScreenController {
    private val prefs = ctx.getSharedPreferences("screen", Context.MODE_PRIVATE)
    @Volatile private var process: Process? = null
    @Volatile var client: VncClient? = null; private set
    @Volatile var lastUse = 0L; private set
    /** The screen's pixels, read straight from Xvfb's framebuffer file (x11vnc only carries input). */
    @Volatile private var fb: dev.opencrow.agent.XvfbFramebuffer? = null
    private val input = Executors.newSingleThreadExecutor()

    var resolution: String
        get() = prefs.getString("resolution", "1280x720") ?: "1280x720"
        set(v) { prefs.edit().putString("resolution", v).apply(); stop() }

    /** "openbox" (light, default) or "xfce" (only if the user installed it). */
    var desktop: String
        get() = prefs.getString("desktop", "openbox") ?: "openbox"
        set(v) { prefs.edit().putString("desktop", v).apply(); stop() }

    /** Trackpad-style mouse (drag moves the cursor) instead of touch (tap where you click). */
    var trackpad: Boolean
        get() = prefs.getBoolean("trackpad", false)
        set(v) { prefs.edit().putBoolean("trackpad", v).apply() }

    val xfceInstalled: Boolean get() = File(linux.rootfs, "usr/bin/xfce4-session").exists()
    val running: Boolean get() = process?.isAlive == true && client?.connected == true

    fun touch() { lastUse = System.currentTimeMillis() }

    /** The phone's own screen size (landscape, even numbers): the sharpest choice. */
    fun phoneResolution(): String {
        val m = ctx.resources.displayMetrics
        val w = maxOf(m.widthPixels, m.heightPixels) and 1.inv(); val h = minOf(m.widthPixels, m.heightPixels) and 1.inv()
        return "${w}x$h"
    }

    @Synchronized
    override fun start(): String? {
        touch()
        if (running) return null
        stop()
        if (!linux.installed) return "Linux isn't installed (Settings > Misc > Linux environment)"
        if (listOf("usr/bin/Xvfb", "usr/bin/x11vnc", "usr/bin/openbox", "usr/bin/xterm", "usr/bin/tint2", "usr/share/fonts/misc").any { !File(linux.rootfs, it).exists() }) {
            onStatus("Installing the screen (about 15 MB, once)…")
            val r = linux.run(project(), storage(), "apk add -q xvfb x11vnc openbox xterm tint2 font-dejavu font-misc-misc xsetroot adwaita-icon-theme hicolor-icon-theme librsvg 2>&1 | tail -5", 900)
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
        startedAt = System.currentTimeMillis()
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
        fb?.close(); fb = null
        pixelClient?.close(); pixelClient = null; frameProblem = null
        client?.close(); client = null
        process?.destroy(); process = null
    }

    /** Stops the screen when nobody has used it for a while (the viewer keeps it alive while open). */
    fun stopIfIdle(viewerOpen: Boolean) {
        if (viewerOpen) { touch(); return }
        if (process != null && System.currentTimeMillis() - lastUse > IDLE_MS) stop()
    }

    /** The last lines of the screen session's logs, for the Screen's Logs view. */
    fun logs(): String = (frameProblem?.let { "--- screen file\n$it\n\n" } ?: "") +
        listOf("oc-xvfb.log" to "Xvfb", "oc-desktop.log" to "desktop", "oc-launch.log" to "programs", "oc-openbox.log" to "openbox", "oc-vnc.log" to "x11vnc", "oc-vnc2.log" to "x11vnc (fallback)")
        .mapNotNull { (f, label) ->
            val text = runCatching { File(linux.rootfs, "tmp/$f").readText() }.getOrNull() ?: return@mapNotNull null
            val lines = text.lines().filter { it.isNotBlank() && !it.contains("xkbcomp") && !it.startsWith(">") }.takeLast(15)
            if (lines.isEmpty()) null else "--- $label\n" + lines.joinToString("\n")
        }.joinToString("\n\n").ifEmpty { "No logs yet." }

    /** XFCE's log when it failed to start (it fell back to Openbox), else null. */
    fun desktopProblem(): String? = runCatching {
        val log = File(linux.rootfs, "tmp/oc-desktop.log").takeIf { it.exists() }?.readText() ?: return null
        if (!log.contains("desktop exited")) null
        else log.lines().filter { it.isNotBlank() && !it.contains("xkbcomp") && !it.startsWith(">") }.takeLast(8).joinToString("\n")
    }.getOrNull()

    override fun size(): Pair<Int, Int>? = client?.takeIf { it.connected }?.let { it.width to it.height }
        ?: readFrame()?.let { it.first to it.second }

    override fun launch(command: String): String? {
        start()?.let { return it }
        touch()
        // The session reads commands from this FIFO and runs them in the background.
        val fifo = File(linux.rootfs, "tmp/.oc-launch")
        val t = thread { runCatching { fifo.appendText(command.replace('\n', ' ') + "\n") } }
        t.join(5_000)
        return if (t.isAlive) "the screen session isn't reading commands" else null
    }

    /** The current screen into [reuse] when it fits; null when the screen isn't running. */
    fun readFrame(reuse: IntArray? = null): Triple<Int, Int, IntArray>? {
        val f = fb ?: synchronized(this) {
            fb ?: openFramebuffer()?.also { fb = it }
        }
        if (f != null) {
            val out = reuse?.takeIf { it.size == f.width * f.height } ?: IntArray(f.width * f.height)
            return runCatching { f.read(out); Triple(f.width, f.height, out) }
                .onFailure { frameProblem = "reading the screen file failed: ${it.message}" }.getOrNull()
        }
        // Fallback: if the screen file can't be used, get pixels from a second x11vnc (slower).
        if (process?.isAlive == true && System.currentTimeMillis() - startedAt > 4_000) {
            val c = pixelClient ?: synchronized(this) { pixelClient ?: startPixelFallback() } ?: return null
            if (!c.connected) return null
            val (w, h, px) = c.snapshot()
            return if (w > 0) Triple(w, h, px) else null
        }
        return null
    }

    /** Why the fast screen path isn't working, shown in the Screen while it falls back. */
    @Volatile var frameProblem: String? = null; private set
    @Volatile private var pixelClient: VncClient? = null
    @Volatile private var startedAt = 0L

    private fun openFramebuffer(): dev.opencrow.agent.XvfbFramebuffer? {
        if (process?.isAlive != true) return null
        val file = File(linux.rootfs, "tmp/.oc-fb/Xvfb_screen0")
        if (!file.exists()) { frameProblem = "Xvfb made no screen file (${file.parentFile?.list()?.joinToString().orEmpty()})"; return null }
        return runCatching { dev.opencrow.agent.XvfbFramebuffer(file) }
            .onFailure { frameProblem = "can't read the screen file (${file.length()} bytes): ${it.message}" }
            .getOrNull()?.also { frameProblem = null }
    }

    private fun startPixelFallback(): VncClient? {
        if (launch("x11vnc -display :1 -localhost -rfbport ${PORT + 1} -forever -shared -nopw -noshm -noxdamage -quiet >/tmp/oc-vnc2.log 2>&1") != null) return null
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            val c = VncClient(port = PORT + 1)
            if (runCatching { c.connect(2_000) }.isSuccess) { pixelClient = c; return c }
            Thread.sleep(300)
        }
        return null
    }

    override fun screenshot(): EncodedImage? {
        touch()
        val (w, h, px) = readFrame() ?: return null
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
        val bg = "xsetroot -solid '#2b3038' 2>/dev/null"
        val desktopCmd = if (xfce) {
            // No compositor (shadows, transparency): without a GPU in the X server it makes everything lag.
            "( mkdir -p /root/.config/xfce4/xfconf/xfce-perchannel-xml; " +
                "[ -f /root/.config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml ] || printf '%s' " +
                "'<?xml version=\"1.0\" encoding=\"UTF-8\"?><channel name=\"xfwm4\" version=\"1.0\"><property name=\"general\" type=\"empty\">" +
                "<property name=\"use_compositing\" type=\"bool\" value=\"false\"/></property></channel>' " +
                "> /root/.config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml; " +
                "gdk-pixbuf-query-loaders --update-cache 2>/dev/null; gtk-update-icon-cache -q -f /usr/share/icons/hicolor 2>/dev/null; " +
                "gtk-update-icon-cache -q -f /usr/share/icons/Adwaita 2>/dev/null; " +
                "dbus-uuidgen --ensure 2>/dev/null; mkdir -p /tmp/runtime-root; chmod 700 /tmp/runtime-root; " +
                "export XDG_RUNTIME_DIR=/tmp/runtime-root; dbus-launch --exit-with-session startxfce4 >/tmp/oc-desktop.log 2>&1; " +
                "echo \"desktop exited (code ${d}?)\" >>/tmp/oc-desktop.log; openbox >>/tmp/oc-openbox.log 2>&1 )"
        } else {
            // Openbox draws nothing by itself: set a background after it starts and open a terminal,
            // so the screen isn't an empty black rectangle. Long-press the background for its menu.
            "( rm -f /tmp/oc-desktop.log; openbox >/tmp/oc-openbox.log 2>&1 & sleep 1.5; $bg; tint2 >>/tmp/oc-openbox.log 2>&1 & " +
                "(cd /workspace && xterm -geometry 100x28+30+30 -fa Monospace -fs 11 >>/tmp/oc-launch.log 2>&1 &); wait )"
        }
        return """
            rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 /tmp/.oc-launch /tmp/.oc-fb/Xvfb_screen0; mkdir -p /tmp/.X11-unix /tmp/.oc-fb; mkfifo /tmp/.oc-launch
            Xvfb :1 -screen 0 ${w}x${h}x24 -fbdir /tmp/.oc-fb -noreset -nolisten tcp -ac >/tmp/oc-xvfb.log 2>&1 &
            export DISPLAY=:1
            i=0; while [ ! -e /tmp/.X11-unix/X1 ] && [ ${d}i -lt 100 ]; do sleep 0.1; i=${d}((i+1)); done
            xsetroot -solid '#1e2228' 2>/dev/null
            $desktopCmd &
            x11vnc -display :1 -localhost -rfbport $PORT -forever -shared -nopw -nofb >/tmp/oc-vnc.log 2>&1 &
            while true; do if read -r cmd < /tmp/.oc-launch; then (cd /workspace && sh -c "${d}cmd") >>/tmp/oc-launch.log 2>&1 & fi; done
        """.trimIndent()
    }

    companion object {
        const val PORT = 5901
        const val IDLE_MS = 10 * 60_000L
    }
}
