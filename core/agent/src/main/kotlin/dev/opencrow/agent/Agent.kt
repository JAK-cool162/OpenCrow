package dev.opencrow.agent

import dev.opencrow.cost.BudgetGuard
import dev.opencrow.cost.BudgetVerdict
import dev.opencrow.cost.CostLedger
import dev.opencrow.cost.TurnRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray

sealed interface AgentEvent {
    data class TextDelta(val text: String) : AgentEvent
    data class ReasoningDelta(val text: String) : AgentEvent
    data class ToolStarted(val callId: String, val name: String, val arguments: String) : AgentEvent
    data class ToolFinished(val callId: String, val name: String, val result: ToolResult) : AgentEvent
    data class StepCompleted(val record: TurnRecord) : AgentEvent
    data class Warning(val verdict: BudgetVerdict) : AgentEvent
    data class Failed(val message: String) : AgentEvent
    /** The request failed on the network and is being retried; drop any partial streamed text. */
    data class Retrying(val attempt: Int, val maxAttempts: Int, val reason: String) : AgentEvent
    data object Finished : AgentEvent
}

/** Decides whether a tool call that changes something may run. */
fun interface Approver {
    suspend fun approve(call: ToolCall): Boolean
}

/**
 * The agent loop: send history, run requested tools, append results, repeat.
 *
 * Cache rules (taken from DeepSeek Harness):
 *  1. History is append-only. Nothing already sent is ever edited or reordered.
 *  2. The system prompt is written once, as the first message, and never changes.
 *  3. The tool list is frozen per chat: saved when the chat starts ([ConversationStore.tools]),
 *     so installing a plugin or connecting GitHub only changes new chats.
 *  4. One stable session id per project ([ConversationStore.sessionId]).
 *  5. The user's text goes in unchanged: no pasted history, no timestamps up front.
 */
class Agent(
    private val store: ConversationStore,
    private val llm: LlmClient,
    private val workspace: Workspace,
    private val ledger: CostLedger,
    private val guard: BudgetGuard?,
    private val approver: Approver,
    private val model: () -> String,
    private val systemPrompt: String,
    private val maxSteps: Int = 50,
    private val onUsage: (TurnRecord, String?) -> Unit = { _, _ -> },
    private val retryDelaysMs: List<Long> = listOf(2_000, 5_000, 10_000),
    /** Extra tools (GitHub, plugins) offered to chats started from now on. */
    extraTools: List<ToolProvider> = emptyList(),
) {
    private val toolbox = Toolbox(listOf(WorkspaceTools(workspace)) + extraTools)

    /**
     * The chat's tool declarations. Saved at the chat's first message and reused for every
     * request after, so the request prefix never changes. Chats from before tools were
     * saved used exactly [Workspace.DEFINITIONS]; they keep that.
     */
    private fun chatTools(): JsonArray {
        store.tools()?.let { saved -> return AgentJson.parseToJsonElement(saved).jsonArray }
        val tools = if (store.messages().isEmpty()) toolbox.definitions() else Workspace.DEFINITIONS
        store.saveTools(tools.toString())
        return tools
    }

    @Volatile private var cancel: CancelToken? = null

    val isRunning: Boolean get() = cancel != null

    fun stop() { cancel?.cancel() }

    suspend fun send(userText: String, emit: (AgentEvent) -> Unit) = withContext(Dispatchers.IO) {
        val token = CancelToken()
        cancel = token
        try {
            repairInterruptedToolRound()
            chatTools()
            if (store.messages().isEmpty()) store.append(ChatMessage.system(systemPrompt))
            store.append(ChatMessage.user(userText))
            loop(token, emit)
        } finally {
            cancel = null
            emit(AgentEvent.Finished)
        }
    }

    private suspend fun loop(token: CancelToken, emit: (AgentEvent) -> Unit) {
        val sessionId = store.sessionId
        repeat(maxSteps) {
            guard?.check(sessionId)?.forEach { v ->
                when (v) {
                    is BudgetVerdict.Stop -> {
                        emit(AgentEvent.Failed("Spending limit reached: $%.4f of $%.2f. Raise it in Settings.".format(v.spentUsd, v.limitUsd)))
                        return
                    }
                    BudgetVerdict.Ok -> Unit
                    else -> emit(AgentEvent.Warning(v))
                }
            }
            val requestModel = model()
            val response = requestWithRetry(sessionId, requestModel, token, emit) ?: return
            store.append(response.message)
            response.usage?.let { u ->
                val record = ledger.record(sessionId, u, requestModel, requestId = response.requestId)
                onUsage(record, response.rawUsage)
                emit(AgentEvent.StepCompleted(record))
            }
            val calls = response.message.toolCalls.orEmpty()
            if (calls.isEmpty()) return
            for (call in calls) {
                if (token.cancelled) {
                    store.append(ChatMessage.tool(call.id, "Cancelled by the user before running."))
                    continue
                }
                emit(AgentEvent.ToolStarted(call.id, call.function.name, call.function.arguments))
                val result = if (toolbox.isReadOnly(call) || approver.approve(call)) {
                    runInterruptible { toolbox.run(call) }
                } else {
                    ToolResult("The user declined this action.", isError = true)
                }
                store.append(ChatMessage.tool(call.id, result.text).copy(images = result.images))
                emit(AgentEvent.ToolFinished(call.id, call.function.name, result))
            }
            if (token.cancelled) {
                emit(AgentEvent.Failed("Stopped."))
                return
            }
        }
        emit(AgentEvent.Failed("Stopped after $maxSteps steps. Send another message to continue."))
    }

    /**
     * Sends one request. Network drops and temporary server errors are retried: nothing
     * is appended to the history until a response completes, so a retry sends exactly
     * the same bytes and still hits the cache.
     */
    private suspend fun requestWithRetry(sessionId: String, model: String, token: CancelToken, emit: (AgentEvent) -> Unit): LlmResponse? {
        var attempt = 0
        while (true) {
            try {
                return runInterruptible {
                    llm.complete(sessionId, model, store.messages(), chatTools(), token) { d ->
                        when (d) {
                            is LlmDelta.Text -> emit(AgentEvent.TextDelta(d.text))
                            is LlmDelta.Reasoning -> emit(AgentEvent.ReasoningDelta(d.text))
                        }
                    }
                }
            } catch (e: LlmException) {
                if (token.cancelled) { emit(AgentEvent.Failed("Stopped.")); return null }
                val retryable = e.httpStatus == null || e.httpStatus == 429 || e.httpStatus >= 500
                if (!retryable || attempt >= retryDelaysMs.size) {
                    emit(AgentEvent.Failed(friendly(e)))
                    return null
                }
                emit(AgentEvent.Retrying(attempt + 1, retryDelaysMs.size, e.message ?: "network error"))
                delay(retryDelaysMs[attempt])
                attempt++
                if (token.cancelled) { emit(AgentEvent.Failed("Stopped.")); return null }
            }
        }
    }

    private fun friendly(e: LlmException): String = when (e.httpStatus) {
        401 -> "DeepSeek rejected the API key. Check it in Settings."
        402 -> "Your DeepSeek balance is empty. Top up at platform.deepseek.com."
        400 -> "DeepSeek rejected the request: ${e.message}"
        null -> "Connection lost: ${e.message?.removePrefix("network error: ")}. Check your internet and send again."
        else -> e.message ?: "request failed"
    }

    /** If the app died mid tool round, answer the open calls (by appending) so the history stays valid. */
    private fun repairInterruptedToolRound() {
        val messages = store.messages()
        val lastAssistant = messages.indexOfLast { it.role == "assistant" }
        if (lastAssistant < 0) return
        val answered = messages.drop(lastAssistant + 1).mapNotNull { it.toolCallId }.toSet()
        messages[lastAssistant].toolCalls.orEmpty().filter { it.id !in answered }.forEach {
            store.append(ChatMessage.tool(it.id, "Interrupted: the app stopped before this ran."))
        }
    }

    companion object {
        /**
         * Written once per chat as its first message. No dates or device state.
         * @param github whether GitHub tools are part of this chat's tool list.
         */
        fun defaultSystemPrompt(projectName: String, github: Boolean = false): String = ("""
            You are OpenCrow, a coding agent running on the user's Android phone.
            You work inside the project "$projectName". All paths are relative to the project root.

            Tools: read_file, write_file, edit_file, list_dir, search, run_shell.
            - Read a file before you edit it. Use edit_file for small changes and write_file for new files.
            - run_shell uses the Android system shell (toybox). Common commands like ls, cat, grep, sed,
              find, mkdir and cp exist. git, python, node and compilers are usually not installed.
            - Keep tool output small: use search and line ranges instead of reading huge files.
            - The shell has no curl, wget, python, node or git, and can't make HTTPS requests. For anything on
              the web use the fetch tool (it saves files too). To look at a picture, use view_image.
            - Plugins are shell scripts; a plugin can declare a download step (url and target) that the app
              performs before the script runs, since the shell itself has no network access.
            - Phone storage: if the user turned on storage access in OpenCrow, absolute paths under /storage
              also work: /storage/emulated/0 is the phone's shared storage and USB drives appear as
              /storage/<ID> (list_dir /storage to find them). Without that setting those paths are refused.
              Writing outside the project always asks the user first.
            - Web pages and games: OpenCrow can run HTML files itself. After writing an .html file, tell the user
              to tap "Preview" on that step (or open it from Files). Don't start a web server for this.

            - create_plugin makes a reusable tool for later chats (a shell script with declared parameters).
              Plugins become available in the next new chat.

            Spend as few output tokens as possible; they cost far more than reading:
            - Change files with edit_file. Rewrite a whole file only when most of it changes.
            - Don't re-read a file you just wrote, and don't run commands just to look around.
            - Do the work instead of describing it; skip plans and summaries the user didn't ask for.

            Be direct. When a task is done, say what you changed in a few lines. Don't use emoji.
        """.trimIndent() + if (github) "\n\n" + """
            GitHub is connected (github_api, github_clone, github_push).
            - github_api calls the GitHub REST API, e.g. GET /repos/{owner}/{repo}/actions/runs, or
              POST /repos/{owner}/{repo}/actions/workflows/{file}/dispatches with {"ref":"main"} to run a workflow.
            - github_clone downloads a repository into the project; github_push commits project files to a branch.
            - Anything that changes GitHub asks the user first.
        """.trimIndent() else "")
    }
}
