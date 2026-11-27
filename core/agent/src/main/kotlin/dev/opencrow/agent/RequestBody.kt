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
    fun build(model: String, messages: List<ChatMessage>, tools: JsonArray, maxTokens: Int? = null): String = buildString {
        append("{\"model\":").append(AgentJson.encodeToString(model))
        append(",\"messages\":[")
        messages.forEachIndexed { i, m ->
            if (i > 0) append(',')
            append(wireMessage(m))
        }
        append("],\"tools\":").append(tools.toString())
        if (maxTokens != null) append(",\"max_tokens\":").append(maxTokens)
        append(",\"stream\":true,\"stream_options\":{\"include_usage\":true}}")
    }

    /**
     * One message as sent on the wire. `reasoning_content` goes back only on assistant
     * messages that made tool calls (DeepSeek thinking mode needs it to continue a
     * tool round). The rule depends only on the message itself, so a message always
     * serializes the same way, whatever comes after it.
     */
    fun wireMessage(m: ChatMessage): String {
        val sent = if (m.role == "assistant" && m.toolCalls.isNullOrEmpty()) m.copy(reasoningContent = null) else m
        return AgentJson.encodeToString(sent)
    }

    internal fun encode(element: JsonElement): String = AgentJson.encodeToString(element)
}
