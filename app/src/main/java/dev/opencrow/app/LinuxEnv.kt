package dev.opencrow.app

import android.content.Context
import dev.opencrow.agent.Http
import dev.opencrow.agent.TarGz
import dev.opencrow.agent.ToolResult
import dev.opencrow.agent.Workspace
import java.io.File
import java.security.MessageDigest

/**
 * OpenCrow's Linux environment: Alpine Linux's minimal root filesystem (about 4 MB, downloaded
 * once and checked against a pinned SHA-256), run through proot, which ships inside the APK as
 * libproot.so. Packages are added on demand by the agent with `apk add`, so only what a task
 * needs is ever downloaded.
 */
class LinuxEnv(private val ctx: Context) {
    val home = File(ctx.filesDir, "linux")
    val rootfs = File(home, "rootfs")
    private val marker = File(home, ".installed")
    private val tmp = File(home, "tmp")
    private val nativeDir = File(ctx.applicationInfo.nativeLibraryDir)
    private val proot = File(nativeDir, "libproot.so")
    private val loader = File(nativeDir, "libprootloader.so")

    private val virgl = File(nativeDir, "libvirgl.so")
    /** The app's plugins folder, shown inside Linux at /opt/opencrow-plugins. */
    var pluginsDir: File? = null
    private val prefs = ctx.getSharedPreferences("linux", Context.MODE_PRIVATE)

    val installed: Boolean get() = marker.exists() && File(rootfs, "bin/busybox").exists()
    val supported: Boolean get() = proot.exists() && loader.exists()

    /** Downloads, verifies and unpacks Alpine. [progress] gets 0..1 for the download, then the file count. */
    fun install(progress: (String) -> Unit) {
        check(supported) { "this phone's CPU isn't supported (64-bit ARM only)" }
        home.mkdirs()
        val archive = File(home, "rootfs.tar.gz")
        progress("Downloading Alpine Linux (4 MB)…")
        Http.download(URL, archive)
        val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        if (sha != SHA256) { archive.delete(); error("download didn't match the expected checksum; try again") }
        progress("Unpacking…")
        rootfs.deleteRecursively()
        archive.inputStream().use { TarGz.extract(it, rootfs) { n -> if (n % 20 == 0) progress("Unpacking… $n files") } }
        archive.delete()
        File(rootfs, "etc/resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        File(rootfs, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        File(rootfs, "workspace").mkdirs()
        File(rootfs, "storage").mkdirs()
        tmp.mkdirs()
        // Check it actually runs before calling it installed.
        progress("Testing…")
        val test = run(File(ctx.cacheDir, "linux-test").apply { mkdirs() }, null, "cat /etc/alpine-release", 60)
        if (test.isError) error("Linux didn't start: ${test.text.take(300)}")
        marker.writeText(test.text.lineSequence().first().trim())
        progress("Installed")
    }

    fun remove() { stopGpu(); home.deleteRecursively() }

    // ---------- GPU (virgl) ----------
    // virgl_test_server runs as an Android program, so it can use the phone's own EGL/GLES driver.
    // Inside Linux, Mesa's virpipe driver sends OpenGL commands to it over a socket in /tmp.

    /** The APK carries the virgl server (built in CI; a build without it has no GPU option). */
    val gpuSupported: Boolean get() = virgl.exists()

    /** OpenCrow's own Mesa with the virgl driver (Alpine's has none), in /opt/opencrow-gl. */
    private val glDir get() = File(rootfs, "opt/opencrow-gl")
    val glInstalled: Boolean get() = File(glDir, "lib/libEGL.so.1").exists()

    /** Downloads OpenCrow's Mesa build (checked against its published SHA-256) and the libraries it needs. */
    fun installGl(progress: (String) -> Unit) {
        val base = "https://github.com/JAK-cool162/OpenCrow/releases/download/$GL_TAG"
        progress("Downloading the GPU driver (about 7 MB)…")
        val archive = File(home, "opencrow-gl.tar.gz")
        Http.download("$base/opencrow-gl-aarch64.tar.gz", archive)
        val want = File(home, "opencrow-gl.sha256").also { Http.download("$base/opencrow-gl-aarch64.tar.gz.sha256", it) }.readText().trim().take(64)
        val sha = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        File(home, "opencrow-gl.sha256").delete()
        if (sha != want) { archive.delete(); error("download didn't match its checksum; try again") }
        progress("Unpacking…")
        glDir.deleteRecursively()
        File(rootfs, "opt").mkdirs()
        archive.inputStream().use { TarGz.extract(it, File(rootfs, "opt")) { } }
        archive.delete()
        progress("Installing libraries…")
        val r = run(File(home, "tmp").apply { mkdirs() }, null,
            "apk add --no-progress libx11 libxext libxxf86vm libdrm libxcb libxshmfence zlib zstd-libs libstdc++ libgcc 2>&1 | tail -3", 600)
        if (r.isError) error("couldn't install libraries: ${r.text.take(300)}")
        if (!glInstalled) error("the driver didn't unpack")
    }

    fun removeGl() { glDir.deleteRecursively() }

    var gpuEnabled: Boolean
        get() = gpuSupported && prefs.getBoolean("gpu", false)
        set(v) { prefs.edit().putBoolean("gpu", v).apply(); if (!v) stopGpu() }

    val gpuLog = File(home, "gpu.log")
    private val gpuSocket get() = File(rootfs, "tmp/.virgl_test")
    private var gpuProcess: Process? = null

    /** Starts the GPU server if it isn't running. Returns null when it's ready, else why not. */
    @Synchronized
    fun ensureGpu(): String? {
        if (gpuProcess?.isAlive == true && gpuSocket.exists()) return null
        stopGpu()
        File(rootfs, "tmp").mkdirs(); gpuSocket.delete(); tmp.mkdirs()
        val p = ProcessBuilder(virgl.path, "--use-egl-surfaceless", "--use-gles", "--socket-path", gpuSocket.path)
            .redirectErrorStream(true).redirectOutput(gpuLog)
            .apply { environment()["TMPDIR"] = tmp.path; environment()["LD_LIBRARY_PATH"] = nativeDir.path }
            .start()
        gpuProcess = p
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && p.isAlive && !gpuSocket.exists()) Thread.sleep(50)
        if (gpuSocket.exists() && p.isAlive) return null
        val log = runCatching { gpuLog.readText().takeLast(800) }.getOrDefault("")
        stopGpu()
        return "the GPU server didn't start" + if (log.isBlank()) "" else ":\n$log"
    }

    @Synchronized
    fun stopGpu() { gpuProcess?.destroy(); gpuProcess = null }

    fun sizeBytes(): Long = if (!home.exists()) 0 else home.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun version(): String? = marker.takeIf { it.exists() }?.readText()?.trim()

    /**
     * Runs [command] with /bin/sh inside Alpine as (fake) root. The project is bound at
     * /workspace and, when [storage] is given, phone storage at /storage.
     */
    fun run(project: File, storage: File?, command: String, timeoutSeconds: Int, workdir: String? = null): ToolResult {
        val (cmd, env) = prootCommand(project, storage, command, workdir)
        return Workspace(project).runProcess(cmd, timeoutSeconds, env, replaceEnv = true)
    }

    /** Starts a long-running process inside Linux (MCP command servers); stdin/stdout stay open. */
    fun start(project: File, storage: File?, command: String): Process {
        val (cmd, env) = prootCommand(project, storage, command, null)
        project.mkdirs()
        return ProcessBuilder(cmd).directory(project).apply { environment().clear(); environment().putAll(env) }.start()
    }

    private fun prootCommand(project: File, storage: File?, command: String, workdir: String?): Pair<List<String>, Map<String, String>> {
        val cmd = buildList {
            add(proot.path)
            add("--kill-on-exit"); add("--link2symlink"); add("-0")
            // Emulate System V shared memory (Android has none): X servers, x11vnc and GUI toolkits use it.
            add("--sysvipc")
            add("-r"); add(rootfs.path)
            listOf("/dev", "/proc", "/sys").forEach { add("-b"); add(it) }
            // Android has no /dev/shm; Python's multiprocessing (semaphores) needs a writable one.
            add("-b"); add("${File(home, "shm").apply { mkdirs() }.path}:/dev/shm")
            add("-b"); add("/dev/urandom:/dev/random")
            add("-b"); add("${project.canonicalPath}:/workspace")
            pluginsDir?.let { add("-b"); add("${it.apply { mkdirs() }.canonicalPath}:/opt/opencrow-plugins") }
            if (storage != null) { add("-b"); add("${storage.path}:/storage") }
            add("-w"); add(workdir ?: "/workspace")
            add("/usr/bin/env"); add("-i")
            add("HOME=/root"); add("USER=root"); add("TERM=xterm-256color"); add("LANG=C.UTF-8")
            add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"); add("TMPDIR=/tmp")
            // The virtual screen (when running) is display :1.
            add("DISPLAY=:1")
            // Lets the `opencrow` command tell the app which project /workspace is.
            add("OPENCROW_PROJECT=${project.canonicalPath}")
            // GPU mode: OpenGL from Linux programs goes through OpenCrow's Mesa (virgl driver) to the
            // virgl server in the app, which draws on the phone's GPU. Only when the server is up;
            // otherwise programs use Alpine's Mesa on the CPU as usual.
            if (gpuEnabled && glInstalled && ensureGpu() == null) {
                add("LD_LIBRARY_PATH=/opt/opencrow-gl/lib"); add("LIBGL_DRIVERS_PATH=/opt/opencrow-gl/lib/dri")
                add("GALLIUM_DRIVER=virpipe"); add("LIBGL_ALWAYS_SOFTWARE=1"); add("VTEST_SOCKET_NAME=/tmp/.virgl_test")
            }
            add("/bin/sh"); add("-c"); add(command)
        }
        val env = mapOf(
            "PROOT_LOADER" to loader.path,
            "PROOT_TMP_DIR" to tmp.apply { mkdirs() }.path,
            "PROOT_NO_SECCOMP" to "1",
            "LD_LIBRARY_PATH" to nativeDir.path,
            "PATH" to "/system/bin",
            "HOME" to home.path,
        )
        return cmd to env
    }

    companion object {
        const val URL = "https://dl-cdn.alpinelinux.org/alpine/v3.24/releases/aarch64/alpine-minirootfs-3.24.4-aarch64.tar.gz"
        const val GL_TAG = "linux-gl-26.1.6"
        const val SHA256 = "4b14c18f7e90a063b61462ea1462a5732c154bf6adad594974fe6487cd98a8de"
    }
}
