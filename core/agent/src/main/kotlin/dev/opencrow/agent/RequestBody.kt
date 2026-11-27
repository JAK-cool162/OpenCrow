package dev.opencrow.agent

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/**
 * Builds the chat-completions request body by hand, in a fixed field order.
 *
 * Cache rule: for the same history, the bytes are always the same, and a longer
 * history only adds bytes after the previous request's messages. Nothing here
 * depends on time, randomness, or map ordering.
 */
object RequestBody {
    /**
     * @param effort thinking level: "off", "low", "high" or "max"; null leaves DeepSeek's default (thinking on, high).
     *   Sent as a request option, outside `messages`, so our message bytes stay the same; whether
     *   DeepSeek reuses the cache across a level change isn't documented, so keep one level per chat.
     */
    fun build(model: String, messages: List<ChatMessage>, tools: JsonArray, maxTokens: Int? = null, effort: String? = null): String = buildString {
        append("{\"model\":").append(AgentJson.encodeToString(model))
        append(",\"messages\":[")
        messages.forEachIndexed { i, m ->
            if (i > 0) append(',')
            append(wireMessage(m))
        }
        append("],\"tools\":").append(tools.toString())
        if (maxTokens != null) append(",\"max_tokens\":").append(maxTokens)
        when (effort) {
            null -> Unit
            "off" -> append(",\"thinking\":{\"type\":\"disabled\"}")
            else -> append(",\"thinking\":{\"type\":\"enabled\"},\"reasoning_effort\":").append(AgentJson.encodeToString(effort))
        }
        append(",\"stream\":true,\"stream_options\":{\"include_usage\":true}}")
    }

    /**
     * One message as sent on the wire: exactly as stored, `reasoning_content` included.
     *
     * DeepSeek's docs: for requests that carry `tools` (ours always do), the
     * reasoning_content of all previous turns must be passed back and is concatenated
     * into the context. DeepSeek caches each request up to the end of the model's
     * output, so the next request must repeat that output (reasoning and all) to keep
     * hitting the cache. DeepSeek Harness does the same with its thinking blocks.
     */
    fun wireMessage(m: ChatMessage): String = AgentJson.encodeToString(m)

    internal fun encode(element: JsonElement): String = AgentJson.encodeToString(element)
}
