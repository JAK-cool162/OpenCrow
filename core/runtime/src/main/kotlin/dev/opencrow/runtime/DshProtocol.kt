package dev.opencrow.runtime

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * JSON-RPC 2.0 frames for `dsh --profile sdk`, one JSON object per line over stdio.
 *
 * Method and field names follow the DeepSeek Harness SDK protocol
 * (`packages/sdk/protocol/src/types.ts` upstream). Check them again whenever the
 * pinned version in `runtime/dsh.version` changes.
 */
object DshProtocol {
    const val INITIALIZE = "initialize"
    const val SESSION_PROMPT = "session/prompt"
    const val SESSION_RESUME = "session/resume"
    const val SESSION_WAIT = "session/wait"
    const val SHUTDOWN = "shutdown"

    fun request(id: Int, method: String, params: JsonObject? = null): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        if (params != null) put("params", params)
    }.toString()

    fun initializeParams(cwd: String, provider: String, model: String, maxTokens: Int? = null) = buildJsonObject {
        put("cwd", cwd)
        put("provider", provider)
        put("model", model)
        if (maxTokens != null) put("maxTokens", maxTokens)
    }

    /**
     * Note: upstream, an unknown `sessionId` lazily creates a new session. Sending a
     * fresh id per message therefore throws away the cache every turn. Only
     * [DshSession] should call this, with the project's stable id.
     */
    fun promptParams(sessionId: String, text: String, timeZone: String?) = buildJsonObject {
        put("sessionId", sessionId)
        put("contentBlocks", textBlocks(text))
        if (timeZone != null) put("timeZone", timeZone)
    }

    fun resumeParams(sessionId: String) = buildJsonObject { put("sessionId", sessionId) }

    private fun textBlocks(text: String): JsonArray = buildJsonArray {
        add(buildJsonObject { put("type", "text"); put("text", text) })
    }
}
