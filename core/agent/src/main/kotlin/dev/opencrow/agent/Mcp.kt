package dev.opencrow.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/*
 * Model Context Protocol client: connects to MCP servers and offers their tools to the agent.
 * Two transports: a command run as a child process speaking JSON-RPC over stdin/stdout, and a
 * remote server over Streamable HTTP (JSON or SSE replies, Mcp-Session-Id kept between calls).
 */

class McpException(message: String) : Exception(message)

/** Sends one JSON-RPC message and returns the response with the same id. */
interface McpTransport {
    fun request(message: JsonObject, timeoutMs: Long): JsonObject
    fun notify(message: JsonObject)
    fun close()
}

/** A server started as a process: newline-delimited JSON-RPC on stdin/stdout. */
class StdioTransport(private val process: Process) : McpTransport {
    private val writer = process.outputStream.bufferedWriter()
    private val incoming = LinkedBlockingQueue<JsonObject>()
    private val stderr = StringBuilder()

    init {
        Thread {
            BufferedReader(InputStreamReader(process.inputStream)).useLines { lines ->
                lines.forEach { line ->
                    val t = line.trim()
                    if (t.startsWith("{")) runCatching { AgentJson.parseToJsonElement(t).jsonObject }.getOrNull()?.let { incoming.put(it) }
                }
            }
        }.apply { isDaemon = true; start() }
        Thread {
            process.errorStream.bufferedReader().useLines { lines -> lines.forEach { synchronized(stderr) { if (stderr.length < 4000) stderr.appendLine(it) } } }
        }.apply { isDaemon = true; start() }
    }

    @Synchronized
    override fun request(message: JsonObject, timeoutMs: Long): JsonObject {
        val id = message["id"]
        send(message)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw McpException("the server didn't answer in ${timeoutMs / 1000}s" + errTail())
            val msg = incoming.poll(minOf(left, 500), TimeUnit.MILLISECONDS)
            if (msg == null) {
                if (!process.isAlive) throw McpException("the server exited (code ${process.exitValue()})" + errTail())
                continue
            }
            when {
                msg["id"] == id && (msg.containsKey("result") || msg.containsKey("error")) -> return msg
                // A request from the server (e.g. roots/list): we don't offer those features.
                msg.containsKey("method") && msg.containsKey("id") -> send(buildJsonObject {
                    put("jsonrpc", "2.0"); put("id", msg["id"]!!)
                    put("error", buildJsonObject { put("code", -32601); put("message", "not supported by OpenCrow") })
                })
                else -> Unit // notifications and logs
            }
        }
    }

    override fun notify(message: JsonObject) = send(message)

    private fun send(message: JsonObject) {
        synchronized(writer) { writer.write(message.toString()); writer.write("\n"); writer.flush() }
    }

    private fun errTail(): String = synchronized(stderr) { stderr.toString().trim().takeLast(600).let { if (it.isEmpty()) "" else ":\n$it" } }

    override fun close() { runCatching { process.destroy() } }
}

/** A remote server over MCP's Streamable HTTP transport. */
class HttpTransport(private val url: String, private val headers: Map<String, String> = emptyMap()) : McpTransport {
    @Volatile private var sessionId: String? = null
    @Volatile var protocolVersion: String? = null

    override fun request(message: JsonObject, timeoutMs: Long): JsonObject =
        post(message, timeoutMs) ?: throw McpException("the server sent no reply")

    override fun notify(message: JsonObject) { post(message, 30_000) }

    private fun post(message: JsonObject, timeoutMs: Long): JsonObject? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            connectTimeout = 20_000; readTimeout = timeoutMs.toInt()
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("User-Agent", "OpenCrow")
            sessionId?.let { setRequestProperty("Mcp-Session-Id", it) }
            protocolVersion?.let { setRequestProperty("MCP-Protocol-Version", it) }
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { it.write(message.toString().toByteArray()) }
            val status = conn.responseCode
            conn.getHeaderField("Mcp-Session-Id")?.let { sessionId = it }
            if (status == 202 || status == 204) return null
            if (status !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw McpException("HTTP $status${if (status == 401) " (check the server's token)" else ""}: ${err.take(300)}")
            }
            val id = message["id"]
            val type = conn.contentType.orEmpty()
            if (type.contains("text/event-stream")) {
                BufferedReader(InputStreamReader(conn.inputStream)).use { r ->
                    val data = StringBuilder()
                    while (true) {
                        val line = r.readLine() ?: break
                        when {
                            line.startsWith("data:") -> data.append(line.removePrefix("data:").trim())
                            line.isEmpty() && data.isNotEmpty() -> {
                                val obj = runCatching { AgentJson.parseToJsonElement(data.toString()).jsonObject }.getOrNull()
                                data.clear()
                                if (obj != null && obj["id"] == id && (obj.containsKey("result") || obj.containsKey("error"))) return obj
                            }
                        }
                    }
                }
                return null
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (text.isBlank()) return null
            return AgentJson.parseToJsonElement(text).jsonObject
        } finally {
            conn.disconnect()
        }
    }

    override fun close() {}
}

/** One MCP tool as the server describes it. */
data class McpTool(val name: String, val description: String, val inputSchema: JsonObject)

class McpClient(private val transport: McpTransport) {
    private val ids = AtomicInteger(0)
    var serverName: String? = null; private set

    private fun call(method: String, params: JsonObject?, timeoutMs: Long): JsonElement {
        val msg = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", ids.incrementAndGet()); put("method", method)
            if (params != null) put("params", params)
        }
        val reply = transport.request(msg, timeoutMs)
        (reply["error"] as? JsonObject)?.let { throw McpException(it["message"]?.jsonPrimitive?.contentOrNull ?: it.toString()) }
        return reply["result"] ?: JsonNull
    }

    fun initialize(timeoutMs: Long = 180_000) {
        val result = call("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL)
            put("capabilities", buildJsonObject { })
            put("clientInfo", buildJsonObject { put("name", "OpenCrow"); put("version", "0.3") })
        }, timeoutMs).jsonObject
        serverName = (result["serverInfo"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
        (transport as? HttpTransport)?.protocolVersion = result["protocolVersion"]?.jsonPrimitive?.contentOrNull ?: PROTOCOL
        transport.notify(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") })
    }

    fun listTools(): List<McpTool> {
        val out = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val r = call("tools/list", cursor?.let { c -> buildJsonObject { put("cursor", c) } }, 60_000).jsonObject
            r["tools"]?.jsonArray?.forEach { t ->
                val o = t.jsonObject
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                out += McpTool(name, o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    (o["inputSchema"] as? JsonObject) ?: buildJsonObject { put("type", "object") })
            }
            cursor = r["nextCursor"]?.jsonPrimitive?.contentOrNull
        } while (cursor != null && out.size < 500)
        return out
    }

    /** Calls a tool; text content becomes the result text, images become image parts. */
    fun callTool(name: String, args: JsonObject, timeoutMs: Long = 300_000): ToolResult {
        val r = call("tools/call", buildJsonObject { put("name", name); put("arguments", args) }, timeoutMs).jsonObject
        val text = StringBuilder()
        val images = mutableListOf<String>()
        r["content"]?.jsonArray?.forEach { c ->
            val o = c.jsonObject
            when (o["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> text.appendLine(o["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                "image" -> {
                    val data = o["data"]?.jsonPrimitive?.contentOrNull
                    val mime = o["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                    if (data != null) images += "data:$mime;base64,$data"
                }
                "resource" -> (o["resource"] as? JsonObject)?.let { res ->
                    text.appendLine(res["text"]?.jsonPrimitive?.contentOrNull ?: "[resource ${res["uri"]?.jsonPrimitive?.contentOrNull}]")
                }
                else -> text.appendLine(o.toString())
            }
        }
        if (text.isEmpty() && r["structuredContent"] != null) text.append(r["structuredContent"].toString())
        val isError = r["isError"]?.jsonPrimitive?.contentOrNull == "true"
        return ToolResult(Workspace.capHeadTail(text.toString().trim().ifEmpty { if (images.isEmpty()) "(no output)" else "" }), isError, images.ifEmpty { null })
    }

    fun close() = transport.close()

    companion object { const val PROTOCOL = "2025-06-18" }
}

/** A connected server: its tools are offered as mcp__<server>__<tool>. */
class McpServerTools(
    private val serverId: String,
    private val connect: () -> McpClient,
) {
    @Volatile private var client: McpClient? = null
    @Volatile private var tools: List<McpTool>? = null
    @Volatile var lastError: String? = null; private set

    private fun ensure(): McpClient = client ?: synchronized(this) {
        client ?: connect().also { it.initialize(); client = it }
    }

    fun tools(): List<McpTool> = tools ?: runCatching { ensure().listTools() }
        .onSuccess { tools = it; lastError = null }
        .onFailure { lastError = it.message; client?.close(); client = null }
        .getOrDefault(emptyList())

    fun toolName(tool: String) = McpTools.name(serverId, tool)

    fun call(tool: String, args: JsonObject): ToolResult = try {
        ensure().callTool(tool, args)
    } catch (e: Exception) {
        // One reconnect: the server may have restarted or dropped the session.
        client?.close(); client = null
        runCatching { ensure().callTool(tool, args) }.getOrElse { ToolResult("Error: MCP server $serverId: ${it.message}", true) }
    }

    fun close() { client?.close(); client = null; tools = null }
}

/** Offers every connected server's tools to the agent. */
class McpTools(private val servers: List<McpServerTools>) : ToolProvider {
    override fun definitions(): List<JsonObject> = servers.flatMap { s ->
        s.tools().map { t ->
            buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", s.toolName(t.name))
                    put("description", ("[MCP] " + t.description).take(1024))
                    put("parameters", t.inputSchema)
                })
            }
        }
    }

    override fun handles(name: String) = name.startsWith("mcp__")

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }.getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        for (s in servers) {
            val tool = s.tools().firstOrNull { s.toolName(it.name) == name } ?: continue
            return s.call(tool.name, args)
        }
        return ToolResult("Error: the MCP tool $name isn't available (server removed or not connected)", true)
    }

    companion object {
        /** OpenAI-style tool names: letters, digits, _ and -, at most 64 characters. */
        fun name(server: String, tool: String): String {
            fun clean(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_")
            return "mcp__${clean(server)}__${clean(tool)}".take(64)
        }
    }
}
