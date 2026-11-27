package dev.opencrow.agent

/**
 * Keeps very long chats inside the model's context window, the way DeepSeek Harness's
 * compaction does:
 *
 * 1. Trigger at [thresholdTokens] (default: 80% of a 1M-token window, DSH's default ratio),
 *    or after the provider rejects a request as too long.
 * 2. Trim oversized tool results first (over 8,192 chars: keep the first 4,096 and the last
 *    1,024). If that's enough, no summary is written.
 * 3. Otherwise summarise the older part. The summary request replays the conversation exactly
 *    as the last request sent it and adds one instruction at the end, so almost all of it is
 *    a cache hit. The newest ~16% of the window stays word for word, starting at a user message
 *    so tool calls are never separated from their results.
 *
 * The new history is: the original system prompt, one user message holding the summary in
 * <compacted-summary> tags, then the kept tail. After this one-time rewrite the chat is
 * append-only again.
 */
class Compaction(
    val thresholdTokens: Int = 800_000,
    val retainTokens: Int = 160_000,
) {
    /** Rough token count: about 3.5 characters per token for code and English. */
    fun estimate(messages: List<ChatMessage>): Int = messages.sumOf { m ->
        (m.content?.length ?: 0) + (m.reasoningContent?.length ?: 0) +
            (m.toolCalls?.sumOf { it.function.arguments.length + it.function.name.length } ?: 0) +
            (m.images?.size ?: 0) * 3_600 + 16
    }.let { (it / 3.5).toInt() }

    /** Step 2: oversized tool results trimmed to head and tail. Returns null if nothing changed. */
    fun prune(messages: List<ChatMessage>): List<ChatMessage>? {
        var changed = false
        val out = messages.map { m ->
            val c = m.content
            if (m.role == "tool" && c != null && c.length > PRUNE_THRESHOLD) {
                changed = true
                m.copy(content = c.take(PRUNE_HEAD) + "\n[... ${c.length - PRUNE_HEAD - PRUNE_TAIL} chars pruned to save context ...]\n" + c.takeLast(PRUNE_TAIL))
            } else {
                m
            }
        }
        return if (changed) out else null
    }

    /**
     * Index of the first message to keep verbatim: the earliest user message whose suffix fits
     * in [retainTokens], but never the first user message (something must be summarised).
     * Returns null when there is nothing to summarise.
     */
    fun tailStart(messages: List<ChatMessage>): Int? {
        val users = messages.indices.filter { messages[it].role == "user" }
        if (users.size < 2) return null
        val candidates = users.drop(1)
        return candidates.firstOrNull { estimate(messages.subList(it, messages.size)) <= retainTokens } ?: candidates.last()
    }

    fun rebuild(messages: List<ChatMessage>, summary: String, tailStart: Int): List<ChatMessage> {
        val system = messages.firstOrNull { it.role == "system" }
        return listOfNotNull(system) +
            ChatMessage.user("$SUMMARY_OPEN\n${summary.trim()}\n$SUMMARY_CLOSE\n\nThe conversation continues below from where this summary ends.") +
            messages.subList(tailStart, messages.size)
    }

    companion object {
        const val PRUNE_THRESHOLD = 8_192
        const val PRUNE_HEAD = 4_096
        const val PRUNE_TAIL = 1_024
        const val SUMMARY_OPEN = "<compacted-summary>"
        const val SUMMARY_CLOSE = "</compacted-summary>"

        fun isSummary(m: ChatMessage) = m.role == "user" && m.content?.startsWith(SUMMARY_OPEN) == true

        /** Appended as the last message of the summary request; everything before it is the cached prefix. */
        const val INSTRUCTION = """Context is getting long, so summarise the conversation so far for yourself. Do not call any tools; reply with the summary only.
Include: the user's goals and preferences, what has been done (files created or changed, with paths), key decisions and why, important facts found (commands, errors, URLs), and what remains to do. Keep exact names, paths and values. Be complete but concise."""

        /** Provider messages that mean "the request is longer than the model accepts". */
        fun isContextOverflow(e: LlmException): Boolean {
            val m = e.message.orEmpty().lowercase()
            return e.httpStatus == 400 && ("context" in m || "too long" in m || "maximum" in m && "token" in m)
        }
    }
}
