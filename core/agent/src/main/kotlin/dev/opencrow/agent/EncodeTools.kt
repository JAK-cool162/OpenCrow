package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.FileSystems
import java.util.Base64

/** What the phone's encoder produced. */
class EncodeResult(
    val error: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val frames: Int = 0,
    val audio: Boolean = false,
    val millis: Long = 0,
)

/**
 * `encode_video`: turns numbered image frames (rendered by any script, e.g. Python in Linux)
 * into an MP4 with the phone's hardware H.264 encoder, optionally with a sound track. Much faster
 * than ffmpeg's software encoder inside Linux, which runs on the CPU only.
 *
 * @param encoder encodes [frames] (in order) at [fps] with optional [audio] into [out].
 * @param frame extracts one frame from the finished video, sent back so the agent can check it.
 */
class EncodeTools(
    private val workspace: Workspace,
    private val encoder: (frames: List<File>, fps: Int, audio: File?, out: File) -> EncodeResult,
    private val frame: ((video: File) -> EncodedImage?)? = null,
) : ToolProvider {
    override fun definitions(): List<JsonObject> = listOf(DEF)
    override fun handles(name: String) = name == "encode_video"

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        val pattern = args["frames"]?.jsonPrimitive?.contentOrNull ?: return ToolResult("Error: missing 'frames'", true)
        val outPath = args["out"]?.jsonPrimitive?.contentOrNull ?: return ToolResult("Error: missing 'out'", true)
        val fps = (args["fps"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 120)
        val frames = try { listFrames(pattern) } catch (e: Exception) { return ToolResult("Error: ${e.message}", true) }
        if (frames.isEmpty()) return ToolResult("Error: no PNG/JPEG/WebP frames match $pattern", true)
        if (frames.size > 20_000) return ToolResult("Error: ${frames.size} frames is too many (max 20000)", true)
        val audio = args["audio"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
            val f = try { workspace.resolve(linuxPath(it)) } catch (e: Exception) { return ToolResult("Error: ${e.message}", true) }
            if (!f.isFile) return ToolResult("Error: audio file $it not found", true)
            f
        }
        val out = try { workspace.resolve(linuxPath(outPath)) } catch (e: Exception) { return ToolResult("Error: ${e.message}", true) }
        if (!out.name.endsWith(".mp4", true)) return ToolResult("Error: 'out' must end in .mp4", true)
        out.parentFile?.mkdirs()
        val r = encoder(frames, fps, audio, out)
        if (r.error != null || !out.isFile || out.length() == 0L) return ToolResult("Error: encoding failed: ${r.error ?: "no video was produced"}", true)
        val secs = r.frames.toDouble() / fps
        val text = "Encoded ${r.frames} frames at ${fps}fps (%.1fs), ${r.width}x${r.height}, H.264 on the phone's hardware encoder, ".format(secs) +
            (if (r.audio) "with sound" else "no sound") + ", in %.1fs: ${workspace.display(out)} (${out.length() / 1024} KB).\n".format(r.millis / 1000.0) +
            "A frame from the middle is attached. Call present with this file to give it to the user."
        val img = runCatching { frame?.invoke(out) }.getOrNull()
        return ToolResult(text, images = img?.let { listOf("data:${it.mime};base64," + Base64.getEncoder().encodeToString(it.bytes)) })
    }

    /** Frames matching a glob such as renders/frames/frame_*.png (or a folder), in name order. */
    internal fun listFrames(pattern: String): List<File> {
        val p = linuxPath(pattern)
        val direct = runCatching { workspace.resolve(p) }.getOrNull()
        if (direct != null && direct.isDirectory) return FrameFiles.list(direct, "*")
        val slash = p.lastIndexOf('/')
        val d = if (slash < 0) "." else p.substring(0, slash).ifEmpty { "/" }
        val dir = workspace.resolve(d)
        if (!dir.isDirectory) throw IllegalArgumentException("folder ${workspace.display(dir)} not found")
        return FrameFiles.list(dir, p.substring(slash + 1))
    }

    /** Linux sees the project at /workspace; map those paths back to the project. */
    private fun linuxPath(p: String) = when {
        p == "/workspace" -> "."
        p.startsWith("/workspace/") -> p.removePrefix("/workspace/")
        else -> p
    }

    companion object {
        private val DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"encode_video","description":"Encode numbered image frames into an MP4 (H.264) with the phone's hardware video encoder, optionally adding a sound track. Far faster than ffmpeg inside Linux (CPU only): render frames with any script, then call this instead of encoding with ffmpeg. All frames should be the same size.","parameters":{"type":"object","properties":{"frames":{"type":"string","description":"Glob for the frames, e.g. renders/frames/frame_*.png (PNG, JPEG or WebP), or a folder of frames. Sorted by name, numbers in natural order. /workspace/... paths work too."},"fps":{"type":"integer","description":"Frames per second (default 30)."},"audio":{"type":"string","description":"Optional sound track: WAV (16-bit PCM) or AAC (.m4a/.aac/.mp4). Convert other formats to WAV first."},"out":{"type":"string","description":"Output .mp4 path, e.g. renders/fight.mp4."}},"required":["frames","out"]}}}"""
            ).jsonObject
        }
    }
}

/** Image frames in a folder matching a glob, in natural name order (frame_2 before frame_10). */
object FrameFiles {
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp")

    fun list(dir: File, glob: String): List<File> {
        val matcher = FileSystems.getDefault().getPathMatcher("glob:$glob")
        return dir.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in IMAGE_EXT && matcher.matches(it.toPath().fileName) }
            .sortedWith(compareBy(NaturalOrder) { it.name })
    }

    private object NaturalOrder : Comparator<String> {
        private val parts = Regex("\\d+|\\D+")
        override fun compare(a: String, b: String): Int {
            val x = parts.findAll(a).map { it.value }.toList()
            val y = parts.findAll(b).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val c = if (x[i][0].isDigit() && y[i][0].isDigit()) {
                    x[i].trimStart('0').length.compareTo(y[i].trimStart('0').length).takeIf { it != 0 }
                        ?: x[i].trimStart('0').compareTo(y[i].trimStart('0'))
                } else x[i].compareTo(y[i])
                if (c != 0) return c
            }
            return x.size.compareTo(y.size)
        }
    }
}
