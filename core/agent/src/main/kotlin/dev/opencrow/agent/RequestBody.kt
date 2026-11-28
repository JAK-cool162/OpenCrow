package dev.opencrow.agent

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Builds the chat-completions request body by hand, in a fixed field order.
 *
 * Cache rule: for the same history, the bytes are always the same, and a longer
 * history only adds bytes after the previous request's messages. Nothing here
 * depends on time, randomness, or map ordering.
 */
/** Which flavour of the chat-completions API a provider speaks. */
enum class Dialect {
    /** DeepSeek: thinking controls, reasoning_content resent, prompt_cache_hit_tokens usage. */
    DEEPSEEK,
    /** Standard OpenAI-compatible (OpenAI, OpenRouter, Groq, Gemini, Mistral, local servers...). */
    OPENAI,
}

object RequestBody {
    /**
     * @param effort thinking level: "off", "low", "high" or "max"; null leaves DeepSeek's default (thinking on, high).
     *   Sent as a request option, outside `messages`, so our message bytes stay the same; whether
     *   DeepSeek reuses the cache across a level change isn't documented, so keep one level per chat.
     */
    fun build(
        model: String,
        messages: List<ChatMessage>,
        tools: JsonArray,
        maxTokens: Int? = null,
        effort: String? = null,
        dialect: Dialect = Dialect.DEEPSEEK,
    ): String = buildString {
        append("{\"model\":").append(AgentJson.encodeToString(model))
        append(",\"messages\":[")
        messages.forEachIndexed { i, m ->
            if (i > 0) append(',')
            append(wireMessage(m, keepReasoning = dialect == Dialect.DEEPSEEK))
        }
        append("]")
        // Talk-only chats send no tools at all (some providers reject an empty list).
        if (tools.isNotEmpty()) append(",\"tools\":").append(tools.toString())
        if (maxTokens != null) append(",\"max_tokens\":").append(maxTokens)
        // Thinking controls are DeepSeek's; other providers would reject or ignore them.
        if (dialect == Dialect.DEEPSEEK) when (effort) {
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
    fun wireMessage(m: ChatMessage, keepReasoning: Boolean = true): String {
        // Other providers don't know reasoning_content; dropping it is per message, so still deterministic.
        val msg = if (!keepReasoning && m.reasoningContent != null) m.copy(reasoningContent = null) else m
        return wireMessageExact(msg)
    }

    private fun wireMessageExact(m: ChatMessage): String {
        if (m.images.isNullOrEmpty()) return AgentJson.encodeToString(m)
        // DeepSeek takes images in user, system and tool messages as content parts.
        return buildJsonObject {
            put("role", m.role)
            put("content", buildJsonArray {
                if (!m.content.isNullOrEmpty()) add(buildJsonObject { put("type", "text"); put("text", m.content) })
                m.images.forEach { url ->
                    add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", url) }) })
                }
            })
            if (m.toolCallId != null) put("tool_call_id", m.toolCallId)
        }.toString()
    }

    internal fun encode(element: JsonElement): String = AgentJson.encodeToString(element)
}
