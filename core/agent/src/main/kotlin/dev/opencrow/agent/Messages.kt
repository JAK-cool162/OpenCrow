package dev.opencrow.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One message in the OpenAI-compatible chat format the DeepSeek API accepts. */
@Serializable
data class ChatMessage(
    val role: String,
    val content: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    /**
     * Images as data URLs (stored in the chat, not as file paths, so later requests repeat
     * exactly the same bytes even if the file is deleted). Sent as `image_url` content parts.
     */
    val images: List<String>? = null,
) {
    companion object {
        fun system(text: String) = ChatMessage("system", text)
        fun user(text: String) = ChatMessage("user", text)
        fun tool(callId: String, text: String) = ChatMessage("tool", text, toolCallId = callId)
    }
}

@Serializable
data class ToolCall(val id: String, val type: String = "function", val function: FunctionCall)

@Serializable
data class FunctionCall(val name: String, val arguments: String)

/**
 * The one JSON configuration used for storage and the wire. Fixed settings mean the
 * same message always serializes to the same bytes, which the prompt cache relies on.
 */
internal val AgentJson = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
}
