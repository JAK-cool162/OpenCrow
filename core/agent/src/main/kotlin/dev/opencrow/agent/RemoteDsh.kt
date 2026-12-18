package dev.opencrow.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

/** One chat on the PC, as listed by the bridge (tools/opencrow-bridge). */
data class RemoteChat(val id: String, val title: String, val updated: Long, val messages: Int, val running: Boolean)

data class RemoteInfo(val cwd: String, val model: String, val effort: String, val host: String)

/** The few events the bridge sends. `seq` is its position in the chat log (0 for live-only ones). */
sealed interface RemoteEvent {
    data class User(val text: String) : RemoteEvent
    data class Assistant(val reasoning: String, val text: String, val toolCalls: List<ToolCall>, val inputTokens: Int, val outputTokens: Int, val cachedTokens: Int) : RemoteEvent
    data class ToolResult(val callId: String, val text: String, val isError: Boolean) : RemoteEvent
    data class TurnEnd(val reason: String, val message: String?) : RemoteEvent
    data class Title(val title: String) : RemoteEvent
    data class Status(val running: Boolean) : RemoteEvent
    data class Approval(val requestId: String, val toolName: String?, val callId: String?, val reason: String?) : RemoteEvent
    data class ApprovalDone(val requestId: String) : RemoteEvent
}

class RemoteException(message: String, val code: Int = 0) : IOException(message)

/** Talks to the OpenCrow bridge running next to DeepSeek Harness on a PC. */
class RemoteDshClient(baseUrl: String, private val token: String) {
    private val base = baseUrl.trim().trimEnd('/').let { if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it" }
    private val json = Json { ignoreUnknownKeys = true }

    private fun open(method: String, path: String, body: String? = null, read: Int = 30_000): HttpURLConnection {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 8_000
        c.readTimeout = read
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return c
    }

    private fun call(method: String, path: String, body: JsonObject? = null): JsonObject = try {
        val c = open(method, path, body?.toString())
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            if (code !in 200..299) throw RemoteException(explain(code, obj["error"]?.jsonPrimitive?.contentOrNull), code)
            obj
        } finally { c.disconnect() }
    } catch (e: RemoteException) { throw e } catch (e: IOException) {
        throw RemoteException("Can't reach the PC at $base. Is the bridge running and are you on the same network? (${e.message})")
    }

    private fun explain(code: Int, msg: String?) = when (code) {
        401 -> "The token was refused. Copy it again from the bridge window."
        409 -> msg ?: "That chat is busy."
        else -> msg ?: "The PC answered with error $code."
    }

    fun info(): RemoteInfo = call("GET", "/v1/info").let {
        RemoteInfo(it.str("cwd"), it.str("model"), it.str("effort"), it.str("host"))
    }

    fun chats(): List<RemoteChat> = call("GET", "/v1/sessions")["sessions"]?.jsonArray.orEmpty().map { s ->
        val o = s.jsonObject
        RemoteChat(o.str("id"), o.str("title"), o["updated"]?.jsonPrimitive?.longOrNull ?: 0, o["messages"]?.jsonPrimitive?.intOrNull ?: 0, o["running"]?.jsonPrimitive?.booleanOrNull ?: false)
    }

    fun createChat(): String = call("POST", "/v1/sessions").str("id")

    /** Images are base64 with a mime type (png, jpeg, webp or gif). */
    fun prompt(chatId: String, text: String, images: List<Pair<String, String>> = emptyList()) {
        call("POST", "/v1/sessions/$chatId/prompt", buildJsonObject {
            put("text", text)
            put("images", buildJsonArray { images.forEach { (data, mime) -> add(buildJsonObject { put("data", data); put("mimeType", mime) }) } })
        })
    }

    fun approve(chatId: String, requestId: String, allow: Boolean) {
        call("POST", "/v1/sessions/$chatId/approval", buildJsonObject { put("requestId", requestId); put("outcome", if (allow) "allowed-once" else "rejected") })
    }

    fun stop(chatId: String) { call("POST", "/v1/sessions/$chatId/stop") }

    fun setEffort(effort: String) { call("PUT", "/v1/settings", buildJsonObject { put("effort", effort) }) }

    /**
     * Reads the chat's events (replaying everything after [after], then live) until the connection closes or the
     * calling coroutine is cancelled. Throws [RemoteException] if the connection fails.
     */
    suspend fun stream(chatId: String, after: Int, onEvent: (seq: Int, RemoteEvent) -> Unit) {
        val c = try { open("GET", "/v1/sessions/$chatId/events?after=$after", read = 45_000) } catch (e: IOException) {
            throw RemoteException("Can't reach the PC at $base. (${e.message})")
        }
        val done = CompletableDeferred<Unit>()
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        // A blocked read can't be interrupted, and HttpURLConnection.disconnect() may wait for it. So the read runs on
        // its own thread and a cancelled caller just walks away; the thread ends when the socket closes.
        thread(isDaemon = true, name = "opencrow-remote-stream") {
            try {
                val code = c.responseCode
                if (code != 200) throw RemoteException(explain(code, null), code)
                val data = StringBuilder()
                c.inputStream.bufferedReader().forEachLine { line ->
                    if (cancelled.get()) throw CancellationException()
                    when {
                        line.startsWith("data: ") -> data.append(line.removePrefix("data: "))
                        line.isEmpty() && data.isNotEmpty() -> {
                            parseEvent(data.toString())?.let { (seq, e) -> onEvent(seq, e) }
                            data.setLength(0)
                        }
                    }
                }
                done.complete(Unit)
            } catch (e: RemoteException) { done.completeExceptionally(e)
            } catch (e: CancellationException) { done.complete(Unit)
            } catch (e: IOException) {
                if (cancelled.get()) done.complete(Unit) else done.completeExceptionally(RemoteException("Lost the connection to the PC. (${e.message})"))
            } catch (e: Throwable) { done.completeExceptionally(e)
            } finally { runCatching { c.disconnect() } }
        }
        try { done.await() } catch (e: CancellationException) {
            cancelled.set(true)
            thread(isDaemon = true) { runCatching { c.disconnect() } }
            throw e
        }
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull.orEmpty()

    internal fun parseEvent(text: String): Pair<Int, RemoteEvent>? {
        val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val seq = o["seq"]?.jsonPrimitive?.intOrNull ?: 0
        val e: RemoteEvent = when (o.str("type")) {
            "user" -> RemoteEvent.User(o.str("text"))
            "assistant" -> {
                val u = o["usage"] as? JsonObject
                RemoteEvent.Assistant(
                    o.str("reasoning"), o.str("text"),
                    o["toolCalls"]?.jsonArray.orEmpty().map { t -> t.jsonObject.let { ToolCall(it.str("id"), function = FunctionCall(it.str("name"), it.str("arguments").ifEmpty { "{}" })) } },
                    u?.get("input")?.jsonPrimitive?.intOrNull ?: 0, u?.get("output")?.jsonPrimitive?.intOrNull ?: 0, u?.get("cached")?.jsonPrimitive?.intOrNull ?: 0,
                )
            }
            "tool_result" -> RemoteEvent.ToolResult(o.str("callId"), o.str("text"), o["isError"]?.jsonPrimitive?.booleanOrNull ?: false)
            "turn_end" -> RemoteEvent.TurnEnd(o.str("reason"), o.str("message").ifEmpty { null })
            "title" -> RemoteEvent.Title(o.str("title"))
            "status" -> RemoteEvent.Status(o.str("status") == "running")
            "approval" -> RemoteEvent.Approval(o.str("requestId"), o.str("toolName").ifEmpty { null }, o.str("callId").ifEmpty { null }, o.str("reason").ifEmpty { null })
            "approval_done" -> RemoteEvent.ApprovalDone(o.str("requestId"))
            else -> return null
        }
        return seq to e
    }
}

/**
 * Builds the chat messages the screen already knows how to show from the bridge's events, so a
 * chat running on the PC looks like any other chat. Events are applied once each, in `seq` order.
 */
class RemoteTranscript {
    val messages = mutableListOf<ChatMessage>()
    var title: String? = null; private set
    var lastSeq = 0; private set
    var inputTokens = 0L; private set
    var outputTokens = 0L; private set
    var cachedTokens = 0L; private set

    /** Returns true if the list of messages changed. */
    fun apply(seq: Int, e: RemoteEvent): Boolean {
        if (seq in 1..lastSeq) return false // already seen after a reconnect
        if (seq > 0) lastSeq = seq
        return when (e) {
            is RemoteEvent.User -> messages.add(ChatMessage.user(e.text))
            is RemoteEvent.Assistant -> {
                inputTokens += e.inputTokens; outputTokens += e.outputTokens; cachedTokens += e.cachedTokens
                messages.add(ChatMessage("assistant", e.text.ifEmpty { null }, e.reasoning.ifEmpty { null }, e.toolCalls.ifEmpty { null }))
            }
            is RemoteEvent.ToolResult -> messages.add(ChatMessage.tool(e.callId, if (e.isError && !e.text.startsWith("Error")) "Error: ${e.text}" else e.text))
            is RemoteEvent.TurnEnd -> if (e.reason == "error" && !e.message.isNullOrBlank()) messages.add(ChatMessage("assistant", "The PC reported an error: ${e.message}")) else false
            is RemoteEvent.Title -> { title = e.title; false }
            else -> false
        }
    }

    /** The command or arguments of a tool call, for showing an approval request. */
    fun callFor(callId: String?): ToolCall? =
        messages.asReversed().firstNotNullOfOrNull { m -> m.toolCalls?.firstOrNull { it.id == callId } }
}

/** What the bridge prints: `opencrow-remote://host:port/?token=…&tls=0`, or just an address (with the token typed separately). */
object RemotePairing {
    data class Pair(val baseUrl: String, val token: String?)

    fun parse(text: String): Pair? {
        val t = text.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        if (t.startsWith("opencrow-remote://")) {
            val u = runCatching { java.net.URI(t) }.getOrNull() ?: return null
            val host = u.host ?: return null
            val q = u.rawQuery.orEmpty().split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") } }.toMap()
            val scheme = if (q["tls"] == "1") "https" else "http"
            val port = if (u.port > 0) ":${u.port}" else ""
            return Pair("$scheme://$host$port", q["token"]?.ifBlank { null })
        }
        val withScheme = if (t.contains("://")) t else "http://$t"
        val u = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        if (u.host == null || u.scheme !in listOf("http", "https")) return null
        return Pair(withScheme.trimEnd('/'), null)
    }
}
