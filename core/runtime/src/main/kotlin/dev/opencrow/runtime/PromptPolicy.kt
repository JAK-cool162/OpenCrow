package dev.opencrow.runtime

/**
 * Checks every outgoing prompt. dsh keeps the conversation itself, so a prompt is only
 * the user's new message. Re-pasting history into the prompt (what Mobile-Harness does
 * with its `<conversation_history>` block of up to 160k characters) makes each turn
 * a large, uncached request.
 */
class PromptPolicy(private val maxPromptChars: Int = 32_000) {
    sealed interface Result {
        data object Ok : Result
        data class Rejected(val reason: String) : Result
    }

    fun check(prompt: String): Result = when {
        prompt.isBlank() -> Result.Rejected("empty prompt")
        HISTORY_MARKERS.any { prompt.contains(it, ignoreCase = true) } ->
            Result.Rejected("prompt embeds conversation history; dsh already holds it in the session")
        prompt.length > maxPromptChars ->
            Result.Rejected("prompt is ${prompt.length} chars (limit $maxPromptChars); attach large content as a file instead")
        else -> Result.Ok
    }

    private companion object {
        val HISTORY_MARKERS = listOf("<conversation_history>", "</conversation_history>")
    }
}
