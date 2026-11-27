package dev.opencrow.agent

import dev.opencrow.cost.Usage
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Streamed pieces of one model response. */
sealed interface LlmDelta {
    data class Text(val text: String) : LlmDelta
    data class Reasoning(val text: String) : LlmDelta
}

data class LlmResponse(
    val message: ChatMessage,
    val usage: Usage?,
    val finishReason: String?,
    /** Provider's response id (same on every chunk of one response). */
    val requestId: String? = null,
    /** The provider's usage object exactly as sent, for checking our numbers against its dashboard. */
    val rawUsage: String? = null,
)

class LlmException(message: String, val httpStatus: Int? = null) : Exception(message)

/** Cancels a request in flight. */
class CancelToken {
    @Volatile var cancelled = false
        private set
    @Volatile internal var onCancel: (() -> Unit)? = null

    fun cancel() {
        cancelled = true
        onCancel?.invoke()
    }
}

interface LlmClient {
    /** Blocking: sends one request and streams deltas to [onDelta]. */
    fun complete(
        sessionId: String,
        model: String,
        messages: List<ChatMessage>,
        tools: JsonArray,
        cancel: CancelToken,
        onDelta: (LlmDelta) -> Unit,
    ): LlmResponse
}

/**
 * DeepSeek chat-completions client over plain [HttpURLConnection], so it runs the same
 * on Android and on a desktop JVM without extra libraries.
 */
class DeepSeekClient(
    private val apiKey: () -> String,
    private val baseUrl: String = "https://api.deepseek.com",
    private val userAgent: String = "OpenCrow/0.1",
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 300_000,
    /** Thinking level for each request: "off", "low", "high", "max"; null = DeepSeek default. */
    private val effort: () -> String? = { null },
    /** DEEPSEEK for DeepSeek's API; OPENAI for any other OpenAI-compatible provider. */
    private val dialect: Dialect = Dialect.DEEPSEEK,
    /** Extra request headers (some providers want them, e.g. OpenRouter's app name). */
    private val headers: Map<String, String> = emptyMap(),
) : LlmClient {

    override fun complete(
        sessionId: String,
        model: String,
        messages: List<ChatMessage>,
        tools: JsonArray,
        cancel: CancelToken,
        onDelta: (LlmDelta) -> Unit,
    ): LlmResponse {
        val body = RequestBody.build(model, messages, tools, effort = effort(), dialect = dialect).toByteArray(Charsets.UTF_8)
        val conn = (URL("${baseUrl.trimEnd('/')}/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Authorization", "Bearer ${apiKey()}")
            setRequestProperty("User-Agent", userAgent)
            // Stable per-session id, the same idea as DeepSeek Harness's session header.
            if (dialect == Dialect.DEEPSEEK) setRequestProperty("x-deepseek-harness-session-id", sessionId)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            // No fixed-length streaming mode: with it, the JDK hides the error body of a 401.
        }
        cancel.onCancel = { runCatching { conn.disconnect() } }
        try {
            if (cancel.cancelled) throw LlmException("cancelled")
            conn.outputStream.use { it.write(body) }
            val status = conn.responseCode
            if (status !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw LlmException("HTTP $status: ${err.take(500)}", status)
            }
            return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                SseAccumulator().apply { readFrom(reader, cancel, onDelta) }.result()
            }
        } catch (e: LlmException) {
            throw e
        } catch (e: Exception) {
            if (cancel.cancelled) throw LlmException("cancelled")
            throw LlmException("network error: ${e.message ?: e::class.simpleName}")
        } finally {
            cancel.onCancel = null
            conn.disconnect()
        }
    }
}

/** Folds an OpenAI-style SSE stream into one assistant message plus usage. */
class SseAccumulator {
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val calls = sortedMapOf<Int, PartialCall>()
    private var usage: Usage? = null
    private var rawUsage: String? = null
    private var id: String? = null
    private var finish: String? = null

    private class PartialCall(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

    fun readFrom(reader: BufferedReader, cancel: CancelToken, onDelta: (LlmDelta) -> Unit) {
        while (true) {
            if (cancel.cancelled) throw LlmException("cancelled")
            val line = reader.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") break
            if (data.isEmpty()) continue
            accept(AgentJson.parseToJsonElement(data).jsonObject, onDelta)
        }
    }

    fun accept(chunk: JsonObject, onDelta: (LlmDelta) -> Unit) {
        chunk["error"]?.let { throw LlmException("API error: $it") }
        chunk["id"]?.jsonPrimitive?.contentOrNull?.let { if (id == null) id = it }
        (chunk["usage"] as? JsonObject)?.let { u ->
            rawUsage = u.toString()
            fun n(key: String) = u[key]?.jsonPrimitive?.longOrNull ?: 0L
            val prompt = n("prompt_tokens")
            // DeepSeek reports prompt_cache_hit_tokens; OpenAI-style APIs report prompt_tokens_details.cached_tokens.
            val details = u["prompt_tokens_details"] as? JsonObject
            val hit = u["prompt_cache_hit_tokens"]?.jsonPrimitive?.longOrNull
                ?: details?.get("cached_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val miss = u["prompt_cache_miss_tokens"]?.jsonPrimitive?.longOrNull ?: (prompt - hit).coerceAtLeast(0)
            usage = Usage(hit, miss, n("completion_tokens"))
        }
        val choice = (chunk["choices"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return
        choice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { finish = it }
        val delta = choice["delta"] as? JsonObject ?: return
        delta["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
            text.append(it); onDelta(LlmDelta.Text(it))
        }
        (delta["reasoning_content"] ?: delta["reasoning"])?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.takeIf { it.isNotEmpty() }?.let {
            reasoning.append(it); onDelta(LlmDelta.Reasoning(it))
        }
        (delta["tool_calls"] as? JsonArray)?.forEach { el ->
            val tc = el.jsonObject
            val index = tc["index"]?.jsonPrimitive?.intOrNull ?: 0
            val call = calls.getOrPut(index) { PartialCall() }
            tc["id"]?.jsonPrimitive?.contentOrNull?.let { if (it.isNotEmpty()) call.id = it }
            (tc["function"] as? JsonObject)?.let { f ->
                f["name"]?.jsonPrimitive?.contentOrNull?.let { call.name += it }
                f["arguments"]?.jsonPrimitive?.contentOrNull?.let { call.args.append(it) }
            }
        }
    }

    fun result(): LlmResponse {
        val toolCalls = calls.values.mapIndexed { i, c ->
            ToolCall(id = c.id.ifEmpty { "call_$i" }, function = FunctionCall(c.name, c.args.toString().ifEmpty { "{}" }))
        }
        val message = ChatMessage(
            role = "assistant",
            content = text.toString(),
            reasoningContent = reasoning.takeIf { it.isNotEmpty() }?.toString(),
            toolCalls = toolCalls.ifEmpty { null },
        )
        return LlmResponse(message, usage, finish, id, rawUsage)
    }
}

/** Lists model ids from `GET /models`. */
object DeepSeekModels {
    fun list(apiKey: String, baseUrl: String = "https://api.deepseek.com"): List<String> {
        val conn = (URL("${baseUrl.trimEnd('/')}/models").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            if (conn.responseCode !in 200..299) throw LlmException("HTTP ${conn.responseCode}", conn.responseCode)
            val json = AgentJson.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }).jsonObject
            return json["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Short chat titles, like DeepSeek Harness's session titles. One small non-streaming
 * request with thinking off and no tools, so it costs a fraction of a cent.
 */
object ChatTitles {
    private const val PROMPT =
        "Write a title of 2 to 5 words for this conversation, in the user's language. " +
            "Reply with the title only: no quotes, no punctuation at the end."

    /** Returns the title and the response (for usage accounting). Blocking. */
    fun generate(apiKey: String, baseUrl: String, model: String, userText: String, answer: String): Pair<String, LlmResponse> {
        val convo = "User: ${userText.take(800)}\n\nAssistant: ${answer.take(800)}"
        val body = buildString {
            append("{\"model\":").append(AgentJson.encodeToString(String.serializer(), model))
            append(",\"messages\":[")
            append(RequestBody.wireMessage(ChatMessage.system(PROMPT))).append(',')
            append(RequestBody.wireMessage(ChatMessage.user(convo)))
            append("],\"max_tokens\":24,\"thinking\":{\"type\":\"disabled\"},\"stream\":false}")
        }.toByteArray(Charsets.UTF_8)
        val conn = (URL("${baseUrl.trimEnd('/')}/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) throw LlmException("HTTP ${conn.responseCode}", conn.responseCode)
            val json = AgentJson.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }).jsonObject
            val text = (json["choices"] as? JsonArray)?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
            val acc = SseAccumulator()
            acc.accept(JsonObject(json.filterKeys { it == "id" || it == "usage" })) {}
            val r = acc.result()
            return clean(text) to r.copy(message = ChatMessage("assistant", text))
        } finally {
            conn.disconnect()
        }
    }

    fun clean(raw: String): String = raw.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        .trim().trim('"', '\'', '“', '”', '「', '」', '*', '#', ' ')
        .removePrefix("Title:").trim()
        .trimEnd('.', '!', '?', '。', ':')
        .take(48)

    /** Used when the title request fails: the start of the user's first message. */
    fun fallback(userText: String): String {
        val words = userText.trim().replace(Regex("\\s+"), " ")
        return if (words.length <= 40) words else words.take(40).substringBeforeLast(' ').ifEmpty { words.take(40) } + "…"
    }
}

/**
 * Sends each request to the provider named in the model id. Model ids look like
 * "provider|model" (e.g. "openrouter|anthropic/claude-sonnet-4"); a plain id ("deepseek-flash")
 * goes to [default]. The full id is kept in the chat and the cost ledger, so prices and the
 * cache stay per provider.
 */
class RoutingLlmClient(private val default: LlmClient, private val providers: (String) -> LlmClient?) : LlmClient {
    override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
        val sep = model.indexOf('|')
        if (sep < 0) return default.complete(sessionId, model, messages, tools, cancel, onDelta)
        val client = providers(model.substring(0, sep)) ?: throw LlmException("provider '${model.substring(0, sep)}' isn't set up; add it in Settings > Providers", 400)
        return client.complete(sessionId, model.substring(sep + 1), messages, tools, cancel, onDelta)
    }
}
