package dev.opencrow.app

import dev.opencrow.agent.FrameFiles
import dev.opencrow.agent.RecordResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Paths
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * The phone's GPU and hardware encoder, offered to the Linux environment as a local service.
 * Linux can't load Android's GPU driver, so instead of moving the GPU into Linux, Linux sends
 * jobs here with the `opencrow` command: render an HTML/WebGL page or a GLSL shader on the GPU
 * (recorded with the hardware encoder), or encode image frames into an MP4.
 *
 * Listens on 127.0.0.1 only; every request must carry a random token that only the Linux
 * environment can read (/etc/opencrow/token).
 */
class RenderService(
    private val linux: LinuxEnv,
    private val storageAllowed: () -> Boolean,
    private val allowedRoots: () -> List<File>,
    private val record: (html: File, out: File, seconds: Int, fps: Int) -> RecordResult,
) {
    private var server: ServerSocket? = null
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val renderLock = Any()

    /** Starts the service (once) and installs the `opencrow` command in Linux. */
    @Synchronized
    fun ensureStarted() {
        if (!linux.installed) return
        if (server?.isClosed == false) { writeGuestFiles(server!!.localPort); return }
        val s = (7451..7470).firstNotNullOfOrNull { port ->
            runCatching { ServerSocket(port, 8, InetAddress.getByName("127.0.0.1")) }.getOrNull()
        } ?: return
        server = s
        writeGuestFiles(s.localPort)
        thread(isDaemon = true, name = "opencrow-render") {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(c) }; runCatching { c.close() } }
            }
        }
    }

    private fun writeGuestFiles(port: Int) {
        val dir = File(linux.rootfs, "etc/opencrow").apply { mkdirs() }
        File(dir, "port").writeText("$port\n")
        File(dir, "token").writeText("$token\n")
        File(linux.rootfs, "usr/local/bin").mkdirs()
        File(linux.rootfs, "usr/local/bin/opencrow").apply { writeText(CLI); setExecutable(true, false) }
    }

    private fun handle(c: Socket) {
        c.soTimeout = 30_000
        val input = c.getInputStream().buffered()
        fun line(): String {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0 || b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
            }
            return sb.toString()
        }
        val request = line()
        val headers = mutableMapOf<String, String>()
        while (true) {
            val h = line()
            if (h.isEmpty()) break
            headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len.coerceAtMost(1_000_000)).also { var r = 0; while (r < it.size) { val n = input.read(it, r, it.size - r); if (n < 0) break; r += n } }
        c.soTimeout = 0
        val reply = if (headers["x-opencrow-token"] != token) "error: bad token" else runCatching {
            val args = Json.parseToJsonElement(body.decodeToString()).jsonObject
            when (request.split(' ').getOrNull(1)?.trim('/')) {
                "render" -> render(args)
                "shader" -> shader(args)
                "encode" -> encode(args)
                else -> "error: unknown command"
            }
        }.getOrElse { "error: ${it.message ?: it}" }
        val bytes = (reply.trimEnd() + "\n").toByteArray()
        c.getOutputStream().apply {
            write("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
    }

    // ---------- jobs ----------

    private fun render(a: JsonObject): String {
        val map = PathMap(a)
        val html = map.file(a.str("input") ?: return "error: give the HTML file")
        if (!html.isFile) return "error: ${a.str("input")} not found"
        return recordTo(html, a, map)
    }

    /**
     * Shaders render off-screen on the GPU with a fixed clock (faster than real time, no window
     * needed), straight into the hardware encoder or out as PNG frames.
     */
    private fun shader(a: JsonObject): String {
        val map = PathMap(a)
        val frag = map.file(a.str("input") ?: return "error: give the shader file")
        if (!frag.isFile) return "error: ${a.str("input")} not found"
        val (w, h) = (a.str("size") ?: "1080x1920").lowercase().split('x').map { it.trim().toIntOrNull() ?: 0 }.let { (it.getOrElse(0) { 0 }) to (it.getOrElse(1) { 0 }) }
        if (w !in 16..4096 || h !in 16..4096) return "error: --size must be like 1080x1920"
        val fps = (a.int("fps") ?: 30).coerceIn(1, 120)
        val uniforms = a.str("uniforms")?.let { u ->
            val f = map.file(u)
            if (!f.isFile) return "error: uniforms file $u not found"
            try { GlRenderer.readUniforms(f) } catch (e: Exception) { return "error: can't read $u: ${e.message}" }
        }.orEmpty()
        val seconds = a.str("seconds")?.toDoubleOrNull()
        val frames = when {
            seconds != null -> (seconds * fps).toInt()
            uniforms.size > 1 -> uniforms.size
            else -> 5 * fps
        }.coerceIn(1, 36_000)
        val framesDir = a.str("out-frames")?.let { map.file(it) }
        val outGuest = a.str("out")
        if (framesDir == null && outGuest == null) return "error: give --out file.mp4 or --out-frames DIR"
        val out = outGuest?.let { map.file(it) }
        if (out != null && out.extension.lowercase() != "mp4") return "error: --out must end in .mp4"
        out?.parentFile?.mkdirs()
        val audio = a.str("audio")?.let { map.file(it).takeIf { f -> f.isFile } ?: return "error: audio $it not found" }
        val r = synchronized(renderLock) {
            GlRenderer.run(GlRenderer.Job(frag.readText(), w and 1.inv(), h and 1.inv(), frames, fps, uniforms, audio, if (framesDir == null) out else null, framesDir))
        }
        if (r.error != null) return "error: ${r.error}"
        val speed = "%.1fs (%.0f fps)".format(r.millis / 1000.0, r.frames * 1000.0 / r.millis.coerceAtLeast(1))
        return if (framesDir != null) "ok: rendered ${r.frames} frames ${r.width}x${r.height} on the GPU in $speed -> ${a.str("out-frames")}/frame_00000.png ..."
        else "ok: rendered ${r.frames} frames (%.1fs at ${fps}fps), ${r.width}x${r.height}, on the GPU, H.264 (hardware), ".format(r.frames.toDouble() / fps) +
            (if (r.audio) "with sound" else "no sound") + ", in $speed -> $outGuest"
    }

    private fun recordTo(html: File, a: JsonObject, map: PathMap): String {
        val seconds = (a.int("seconds") ?: 5).coerceIn(1, 120)
        val fps = (a.int("fps") ?: 30).coerceIn(10, 60)
        val outGuest = a.str("out") ?: return "error: give --out file.mp4"
        val out = map.file(outGuest)
        out.parentFile?.mkdirs()
        val started = System.currentTimeMillis()
        val tmpBase = File(out.parentFile, ".opencrow-rec-${System.nanoTime()}")
        val r = synchronized(renderLock) { record(html, tmpBase, seconds, fps) }
        val file = r.file
        if (r.error != null || file == null || !file.isFile) return "error: rendering failed: ${r.error ?: "no video"}"
        // Keep the requested name when the container matches; otherwise use the real extension.
        val target = if (out.extension.equals(file.extension, true)) out else File(out.parentFile, out.nameWithoutExtension + "." + file.extension)
        target.delete(); file.renameTo(target)
        val kind = if (file.extension == "mp4") "MP4 (H.264)" else "WebM"
        return "ok: rendered ${seconds}s at ${fps}fps, ${r.width}x${r.height}, $kind, " +
            (if (r.audio) "with sound" else "no sound") + " in %.1fs -> ${map.guest(target, outGuest)}".format((System.currentTimeMillis() - started) / 1000.0)
    }

    private fun encode(a: JsonObject): String {
        val map = PathMap(a)
        val pattern = a.str("input") ?: return "error: give the frames, e.g. 'frames/*.png'"
        val p = map.file(pattern)
        val frames = if (p.isDirectory) FrameFiles.list(p, "*") else {
            val dir = p.parentFile ?: return "error: bad frames path"
            if (!dir.isDirectory) return "error: folder for $pattern not found"
            FrameFiles.list(dir, p.name)
        }
        if (frames.isEmpty()) return "error: no PNG/JPEG/WebP frames match $pattern"
        val fps = (a.int("fps") ?: 30).coerceIn(1, 120)
        val audio = a.str("audio")?.let { map.file(it).takeIf { f -> f.isFile } ?: return "error: audio $it not found" }
        val outGuest = a.str("out") ?: return "error: give --out file.mp4"
        val out = map.file(outGuest)
        if (out.extension.lowercase() != "mp4") return "error: --out must end in .mp4"
        out.parentFile?.mkdirs()
        val r = HwEncoder.encode(frames, fps, audio, out)
        if (r.error != null) return "error: encoding failed: ${r.error}"
        return "ok: encoded ${r.frames} frames at ${fps}fps, ${r.width}x${r.height}, H.264 (hardware), " +
            (if (r.audio) "with sound" else "no sound") + " in %.1fs -> ${map.guest(out, outGuest)}".format(r.millis / 1000.0)
    }

    /** Linux paths to Android paths: /workspace is the chat's project, /storage the phone, the rest the Alpine root. */
    private inner class PathMap(a: JsonObject) {
        private val project: File? = a.str("project")?.let { File(it).canonicalFile }
            ?.takeIf { p -> allowedRoots().any { r -> p.path.startsWith(r.canonicalPath) } }
        private val cwd = a.str("cwd")?.takeIf { it.startsWith("/") } ?: "/workspace"

        fun file(guestPath: String): File {
            val abs = Paths.get(if (guestPath.startsWith("/")) guestPath else "$cwd/$guestPath").normalize().toString()
            return when {
                abs == "/workspace" || abs.startsWith("/workspace/") ->
                    File(project ?: throw IllegalArgumentException("no project for /workspace"), abs.removePrefix("/workspace").trimStart('/'))
                abs == "/storage" || abs.startsWith("/storage/") ->
                    if (storageAllowed()) File(abs) else throw IllegalArgumentException("phone storage access is off")
                else -> File(linux.rootfs, abs.trimStart('/'))
            }
        }

        /** The Linux path to report back for a file written next to the requested one. */
        fun guest(f: File, requested: String) =
            if (f.name == File(requested).name) requested else (File(requested).parent?.let { "$it/" } ?: "") + f.name
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(k: String) = this[k]?.jsonPrimitive?.intOrNull

    companion object {
        /** The `opencrow` command inside Linux (busybox sh + wget). */
        private val CLI = """#!/bin/sh
# opencrow: the phone's GPU and hardware video encoder, provided by the OpenCrow app.
usage() {
  cat <<'EOF'
Usage:
  opencrow render PAGE.html --seconds N [--fps 30] --out OUT.mp4
      Render an HTML page (canvas, WebGL, Three.js...) on the GPU and record it with the
      hardware encoder, with its Web Audio sound. Records in real time.
  opencrow shader FILE.frag [--size 1080x1920] [--seconds 5] [--fps 30]
                [--uniforms U.json] [--audio SOUND.wav] (--out OUT.mp4 | --out-frames DIR)
      Render a GLSL ES 3.00 fragment shader off-screen on the GPU, faster than real time
      (OpenCrow doesn't need to be on screen). Shadertoy-style mainImage() works; iResolution,
      iTime, iFrame (and u_resolution, u_time) are set from a fixed clock.
      --uniforms drives your own uniforms per frame, e.g. joint positions computed in Python:
      JSON Lines (one object per frame), a JSON array of objects, {"frames":[...]}, or one
      object for all frames. Numbers set float/int, arrays set vecN/matN/uniform arrays
      (e.g. "joints":[[x,y],...] for uniform vec2 joints[26]). Without --seconds, the number
      of frames is the number of uniform objects. --out-frames writes frame_00000.png...
  opencrow encode 'FRAMES/*.png' [--fps 30] [--audio SOUND.wav|.m4a] --out OUT.mp4
      Encode image frames (natural name order) with the hardware H.264 encoder.
render needs OpenCrow open on screen (it records a web page); shader and encode don't.
EOF
}
[ $# -lt 1 ] && { usage; exit 2; }
cmd=$1; shift
case "${'$'}cmd" in render|shader|encode) ;; -h|--help|help) usage; exit 0 ;; *) usage; exit 2 ;; esac
q() { printf '"%s"' "$(printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g')"; }
body="\"cwd\":$(q "${'$'}PWD"),\"project\":$(q "${'$'}{OPENCROW_PROJECT:-}")"
while [ $# -gt 0 ]; do
  case "$1" in
    --seconds|--fps) body="${'$'}body,\"${'$'}{1#--}\":${'$'}2"; shift 2 ;;
    --out|--audio|--size|--uniforms|--out-frames) body="${'$'}body,\"${'$'}{1#--}\":$(q "$2")"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "opencrow: unknown option $1" >&2; exit 2 ;;
    *) body="${'$'}body,\"input\":$(q "$1")"; shift ;;
  esac
done
port=$(cat /etc/opencrow/port 2>/dev/null); token=$(cat /etc/opencrow/token 2>/dev/null)
[ -n "${'$'}port" ] || { echo "opencrow: the OpenCrow app isn't serving (open the app)" >&2; exit 1; }
out=$(wget -q -T 3600 -O - --header "X-OpenCrow-Token: ${'$'}token" --header "Content-Type: application/json" \
  --post-data "{${'$'}body}" "http://127.0.0.1:${'$'}port/${'$'}cmd" 2>&1) || { echo "opencrow: can't reach the OpenCrow app: ${'$'}out" >&2; exit 1; }
echo "${'$'}out"
case "${'$'}out" in ok:*) exit 0 ;; *) exit 1 ;; esac
"""
    }
}
