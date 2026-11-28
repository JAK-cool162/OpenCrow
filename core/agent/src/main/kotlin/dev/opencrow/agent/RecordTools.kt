package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Base64

/** What the app's recorder produced. */
class RecordResult(val file: File?, val mime: String?, val width: Int, val height: Int, val error: String? = null, val audio: Boolean = false)

/**
 * `record_html`: turns an animated HTML page into a video file without the user doing anything.
 * The app opens the page in a recording window, records its largest <canvas> with the phone's
 * hardware encoder (MediaRecorder), and saves the result under renders/. One frame from the
 * middle of the video comes back as an image so the agent can check what it made.
 *
 * @param recorder records [html] for the given seconds and fps into [out] (the app's WebView);
 *   null where no screen is available.
 * @param frame extracts one frame (as an image) from a video file.
 */
class RecordTools(
    private val workspace: Workspace,
    private val recorder: ((html: File, out: File, seconds: Int, fps: Int) -> RecordResult)?,
    private val frame: ((video: File) -> EncodedImage?)? = null,
) : ToolProvider {
    override fun definitions(): List<JsonObject> = listOf(DEF)
    override fun handles(name: String) = name == "record_html"

    override fun run(name: String, argumentsJson: String): ToolResult {
        val rec = recorder ?: return ToolResult("Error: recording isn't available here", true)
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        val path = args["file_path"]?.jsonPrimitive?.contentOrNull ?: return ToolResult("Error: missing 'file_path'", true)
        val html = try { workspace.resolve(path) } catch (e: Exception) { return ToolResult("Error: ${e.message}", true) }
        if (!html.isFile || html.extension.lowercase() !in setOf("html", "htm")) return ToolResult("Error: $path isn't an HTML file", true)
        val seconds = (args["seconds"]?.jsonPrimitive?.intOrNull ?: 5).coerceIn(1, 30)
        val fps = (args["fps"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(10, 60)
        val outDir = File(workspace.root, "renders").apply { mkdirs() }
        val base = args["name"]?.jsonPrimitive?.contentOrNull?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.takeIf { it.isNotBlank() }
            ?: "${html.nameWithoutExtension}-${System.currentTimeMillis() / 1000}"
        val out = File(outDir, base)
        val r = rec(html, out, seconds, fps)
        val file = r.file
        if (r.error != null || file == null || !file.isFile || file.length() == 0L) {
            return ToolResult("Error: recording failed: ${r.error ?: "no video was produced"}", true)
        }
        val kind = when {
            r.mime.orEmpty().contains("mp4") -> "MP4 (H.264)"
            r.mime.orEmpty().contains("webm") -> "WebM"
            else -> r.mime ?: "video"
        }
        val sound = if (r.audio) "with sound" else "no sound (the page played no Web Audio)"
        val text = "Recorded ${seconds}s at ${fps}fps, ${r.width}x${r.height}, $kind, $sound: ${workspace.display(file)} (${file.length() / 1024} KB).\n" +
            "A frame from the middle is attached so you can check it. Call present with this file to give it to the user."
        val img = runCatching { frame?.invoke(file) }.getOrNull()
        return ToolResult(text, images = img?.let { listOf("data:${it.mime};base64," + Base64.getEncoder().encodeToString(it.bytes)) })
    }

    companion object {
        private val DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"record_html","description":"Record an animated HTML page to a video file with sound (saved under renders/). The page's largest <canvas> is recorded with the phone's hardware encoder, together with everything the page plays through Web Audio: draw everything that should appear in the video, text included, on one canvas (WebGL or 2D) and size it to the output you want, e.g. 1080x1920 for a vertical short. Start audio on page load (the recorder also sends one click). Returns the file and one frame for you to check; then call present to give it to the user.","parameters":{"type":"object","properties":{"file_path":{"type":"string","description":"The HTML file to record."},"seconds":{"type":"integer","description":"Length, 1-30 (default 5)."},"fps":{"type":"integer","description":"Frames per second, 10-60 (default 30)."},"name":{"type":"string","description":"Output file name without extension (optional)."}},"required":["file_path"]}}}""",
            ).jsonObject
        }
    }
}
