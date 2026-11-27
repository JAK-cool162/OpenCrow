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
    private val toolsFile = File(dir, "tools.json")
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

    /** Sets the session id before first use (subagents use "<parent>:sub:<n>" so costs roll up to the chat). */
    fun useSessionId(id: String) { if (!idFile.exists()) idFile.writeText(id) }

    /**
     * Compaction only: replaces the history with [messages] in one atomic file swap. The old
     * history is kept next to it as conversation-archive-<n>.jsonl. After this the chat is
     * append-only again.
     */
    @Synchronized
    fun replaceAll(messages: List<ChatMessage>) {
        messages()
        val n = (dir.listFiles()?.count { it.name.startsWith("conversation-archive-") } ?: 0) + 1
        if (log.exists()) log.copyTo(File(dir, "conversation-archive-$n.jsonl"), overwrite = true)
        val tmp = File(dir, "conversation.jsonl.tmp")
        tmp.writeText(messages.joinToString("") { AgentJson.encodeToString(it) + "\n" })
        if (!tmp.renameTo(log)) { log.delete(); tmp.renameTo(log) }
        cache.clear(); cache += messages
    }

    /** The chat's frozen tool declarations (JSON array), or null before the chat starts. */
    fun tools(): String? = toolsFile.takeIf { it.exists() }?.readText()?.ifBlank { null }

    fun saveTools(json: String) { toolsFile.writeText(json) }

    /** "New chat": the only operation that starts an uncached session. */
    @Synchronized
    fun reset() {
        log.delete()
        idFile.delete()
        toolsFile.delete()
        cache.clear()
        loaded = true
    }
}
