package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** An image ready to send to the model. */
class EncodedImage(val mime: String, val bytes: ByteArray, val width: Int? = null, val height: Int? = null)

/** Turns an image file into something small enough to send. The app shrinks images; tests use [RawImageEncoder]. */
fun interface ImageEncoder {
    fun encode(file: File): EncodedImage?
}

/** Sends the file as is when it's a supported format and not too big. */
object RawImageEncoder : ImageEncoder {
    override fun encode(file: File): EncodedImage? {
        if (file.length() > 8L * 1024 * 1024) return null
        val bytes = file.readBytes()
        val mime = sniff(bytes) ?: return null
        return EncodedImage(mime, bytes)
    }

    /** DeepSeek accepts JPEG, PNG, GIF and WebP and checks the content, not the file name. */
    fun sniff(b: ByteArray): String? = when {
        b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
        b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() -> "image/png"
        b.size > 6 && String(b, 0, 4, Charsets.US_ASCII) == "GIF8" -> "image/gif"
        b.size > 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }
}

/**
 * Network and vision tools that the phone's shell can't provide:
 * - fetch: GET an http(s) URL, as readable text or saved to a file (HTTPS works here)
 * - view_image: show an image file to the model (sent as an image in the tool result)
 */
class WebTools(
    private val workspace: Workspace,
    private val encoder: ImageEncoder = RawImageEncoder,
    /** False when the chosen model can't see images (DeepSeek V4 Pro). */
    private val visionAvailable: () -> Boolean = { true },
) : ToolProvider {

    override fun definitions(): List<JsonObject> = DEFS
    override fun handles(name: String) = name in setOf("web_fetch", "read_image", "fetch", "view_image")
    override fun isReadOnly(name: String, args: JsonObject) =
        name == "read_image" || name == "view_image" || args["save_to"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        return try {
            when (name) {
                "web_fetch", "fetch" -> fetch(args)
                "read_image", "view_image" -> viewImage(args)
                else -> ToolResult("Error: unknown tool $name", true)
            }
        } catch (e: Exception) {
            ToolResult("Error: ${e.message ?: e::class.simpleName}", true)
        }
    }

    private fun fetch(args: JsonObject): ToolResult {
        val url = args["url"]?.jsonPrimitive?.contentOrNull ?: return ToolResult("Error: missing 'url'", true)
        val saveTo = args["save_to"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        if (saveTo != null) {
            val target = workspace.resolve(saveTo)
            val r = Http.download(url, target)
            return ToolResult("Saved ${r.bytes} bytes (${r.contentType ?: "unknown type"}) to $saveTo")
        }
        val maxChars = (args["max_chars"]?.jsonPrimitive?.intOrNull ?: 20_000).coerceIn(500, 50_000)
        val r = Http.get(url, 2_000_000)
        val type = r.contentType.orEmpty()
        if (!type.startsWith("text/") && !type.contains("json") && !type.contains("xml") && !type.contains("javascript")) {
            return ToolResult("HTTP ${r.status}, ${r.contentType} (${r.body.size} bytes): not text. Use save_to to save it to a file.", r.status !in 200..299)
        }
        var text = r.body.toString(Charsets.UTF_8)
        if (type.contains("html")) text = htmlToText(text)
        val shown = if (text.length > maxChars) text.take(maxChars) + "\n[cut at $maxChars chars]" else text
        return ToolResult("HTTP ${r.status} ${r.finalUrl}\n\n$shown", r.status !in 200..299)
    }

    private fun viewImage(args: JsonObject): ToolResult {
        if (!visionAvailable()) return ToolResult("Error: the current model can't see images. Ask the user to switch to DeepSeek Flash.", true)
        val path = (args["file_path"] ?: args["path"])?.jsonPrimitive?.contentOrNull ?: return ToolResult("Error: missing 'file_path'", true)
        val file = workspace.resolve(path)
        if (!file.isFile) return ToolResult("Error: not a file: $path", true)
        val img = encoder.encode(file) ?: return ToolResult("Error: $path isn't a JPEG, PNG, GIF or WebP image, or it's too large", true)
        val url = "data:${img.mime};base64," + Base64.getEncoder().encodeToString(img.bytes)
        val size = if (img.width != null && img.height != null) " (${img.width}x${img.height})" else ""
        return ToolResult("Image $path$size is attached below.", images = listOf(url))
    }

    companion object {
        private val DEFS: List<JsonObject> by lazy {
            AgentJson.parseToJsonElement(
                """
                [
                 {"type":"function","function":{"name":"web_fetch","description":"Fetch the content of a specific HTTP(S) URL and return it decoded to text, or save it to a project file with save_to (for images and other binary files).","parameters":{"type":"object","properties":{"url":{"type":"string","description":"The HTTP(S) URL to fetch."},"save_to":{"type":"string","description":"Project path to save the response to instead of returning text."},"max_chars":{"type":"integer","description":"Text to return (default 20000)."}},"required":["url"]}}},
                 {"type":"function","function":{"name":"read_image","description":"Read a PNG/JPEG/WebP/GIF file and return the image itself. Large images are downscaled automatically; don't create thumbnails to inspect an image.","parameters":{"type":"object","properties":{"file_path":{"type":"string","description":"Path to the image file."}},"required":["file_path"]}}}
                ]
                """.trimIndent(),
            ).jsonArray.map { it.jsonObject }
        }

        /** Crude but dependable HTML to text: drop scripts, styles and tags; keep line breaks. */
        fun htmlToText(html: String): String = html
            .replace(Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</(p|div|li|h[1-6]|tr|section|article)>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}

/** Minimal HTTP for tools: follows redirects (including http to https), caps sizes. */
object Http {
    class Response(val status: Int, val contentType: String?, val body: ByteArray, val finalUrl: String)
    class Saved(val bytes: Long, val contentType: String?)

    private fun open(url: String): HttpURLConnection {
        var current = url
        repeat(6) {
            val u = URL(current)
            require(u.protocol == "http" || u.protocol == "https") { "only http and https URLs are supported" }
            val c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000; readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "OpenCrow/0.3 (Android)")
            }
            if (c.responseCode in 300..399) {
                val next = c.getHeaderField("Location") ?: return c
                c.disconnect()
                current = URL(u, next).toString()
            } else {
                return c
            }
        }
        error("too many redirects")
    }

    fun get(url: String, maxBytes: Int): Response {
        val c = open(url)
        try {
            val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
            val body = stream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (out.size() < maxBytes) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, minOf(n, maxBytes - out.size()))
                }
                out.toByteArray()
            } ?: ByteArray(0)
            return Response(c.responseCode, c.contentType, body, c.url.toString())
        } finally {
            c.disconnect()
        }
    }

    fun download(url: String, target: File, maxBytes: Long = 50L * 1024 * 1024): Saved {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode} from $url")
            target.parentFile?.mkdirs()
            var total = 0L
            c.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > maxBytes) { out.close(); target.delete(); error("file is larger than ${maxBytes / 1024 / 1024} MB") }
                        out.write(buf, 0, n)
                    }
                }
            }
            return Saved(total, c.contentType)
        } finally {
            c.disconnect()
        }
    }
}
