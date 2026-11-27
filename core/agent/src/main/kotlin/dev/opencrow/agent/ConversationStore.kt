package dev.opencrow.agent

import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

/**
 * A project's conversation as an append-only JSONL file, plus its session id.
 *
 * Cache rule: messages are only ever appended. After an app restart the same file
 * gives back the same messages, so the next request starts with exactly the bytes
 * DeepSeek already has cached.
 */
class ConversationStore(private val dir: File) {
    private val log = File(dir, "conversation.jsonl")
    private val idFile = File(dir, "session-id")
    private val cache = mutableListOf<ChatMessage>()
    private var loaded = false

    init { dir.mkdirs() }

    val sessionId: String
        get() {
            if (!idFile.exists()) idFile.writeText(UUID.randomUUID().toString())
            return idFile.readText().trim()
        }

    @Synchronized
    fun messages(): List<ChatMessage> {
        if (!loaded) {
            if (log.exists()) {
                log.useLines { lines ->
                    lines.filter { it.isNotBlank() }.forEach { line ->
                        // A half-written last line (app killed mid-write) is skipped, not fatal.
                        runCatching { AgentJson.decodeFromString<ChatMessage>(line) }.onSuccess { cache += it }
                    }
                }
            }
            loaded = true
        }
        return cache.toList()
    }

    @Synchronized
    fun append(message: ChatMessage) {
        messages()
        log.appendText(AgentJson.encodeToString(message) + "\n")
        cache += message
    }

    /** "New chat": the only operation that starts an uncached session. */
    @Synchronized
    fun reset() {
        log.delete()
        idFile.delete()
        cache.clear()
        loaded = true
    }
}
