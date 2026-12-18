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
    /** Output a running command printed so far (a chunk; append it). */
    data class ToolOutput(val callId: String, val chunk: String) : AgentEvent
    data class ToolFinished(val callId: String, val name: String, val result: ToolResult) : AgentEvent
    data class StepCompleted(val record: TurnRecord) : AgentEvent
    data class Warning(val verdict: BudgetVerdict) : AgentEvent
    data class Failed(val message: String) : AgentEvent
    /** The request failed on the network and is being retried; drop any partial streamed text. */
    data class Retrying(val attempt: Int, val maxAttempts: Int, val reason: String) : AgentEvent
    /** Old history was trimmed and/or summarised to stay inside the context window. */
    data class Compacted(val summarised: Boolean, val tokensBefore: Int, val tokensAfter: Int) : AgentEvent
    /** A user message was stored: the one that started the turn, or queued ones handed to the model mid-turn. */
    data class UserMessageAdded(val texts: List<String>) : AgentEvent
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
    private val compaction: Compaction = Compaction(),
    /** False for talk-only chats: no tools are offered, so requests are smaller and cheaper. */
    private val toolsEnabled: Boolean = true,
) {
    private val toolbox = Toolbox(listOf(CodingTools(workspace), LegacyWorkspaceTools(workspace), PresentTools(workspace)) + extraTools)

    /**
     * The chat's tool declarations. Saved at the chat's first message and reused for every
     * request after, so the request prefix never changes. Chats from before tools were
     * saved used exactly [Workspace.DEFINITIONS]; they keep that.
     */
    private fun chatTools(): JsonArray {
        if (!toolsEnabled) return JsonArray(emptyList())
        store.tools()?.let { saved -> return AgentJson.parseToJsonElement(saved).jsonArray }
        val tools = if (store.messages().isEmpty()) toolbox.definitions() else Workspace.DEFINITIONS
        store.saveTools(tools.toString())
        return tools
    }

    @Volatile private var cancel: CancelToken? = null

    val isRunning: Boolean get() = cancel != null

    fun stop() { cancel?.cancel() }

    /** Sends one user message; [images] are data URLs shown to the model with it. */
    /** Messages the user sent while the agent was working; read between steps. */
    val inbox = java.util.concurrent.ConcurrentLinkedQueue<String>()

    suspend fun send(userText: String, images: List<String> = emptyList(), emit: (AgentEvent) -> Unit) = withContext(Dispatchers.IO) {
        val token = CancelToken()
        cancel = token
        try {
            repairInterruptedToolRound()
            chatTools()
            if (store.messages().isEmpty()) store.append(ChatMessage.system(systemPrompt))
            store.append(ChatMessage.user(userText).copy(images = images.ifEmpty { null }))
            // Tell the screen now, so the message and the live "Thinking" show before the first reply finishes.
            emit(AgentEvent.UserMessageAdded(listOf(userText)))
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
            if (!compactIfNeeded(sessionId, requestModel, token, emit, force = false)) return
            overflowed = false
            val response = requestWithRetry(sessionId, requestModel, token, emit)
                ?: if (overflowed && compactIfNeeded(sessionId, requestModel, token, emit, force = true)) {
                    overflowed = false
                    requestWithRetry(sessionId, requestModel, token, emit) ?: return
                } else {
                    return
                }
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
                    runInterruptible {
                        Workspace.liveOutput.set { chunk -> emit(AgentEvent.ToolOutput(call.id, chunk)) }
                        try { toolbox.run(call) } finally { Workspace.liveOutput.remove() }
                    }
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
            // Messages the user queued while tools ran: added after the tool results (append-only,
            // so the cache still holds) and the model reads them on its next step.
            val queued = generateSequence { inbox.poll() }.toList()
            if (queued.isNotEmpty()) {
                store.append(ChatMessage.user(queued.joinToString("\n\n")))
                emit(AgentEvent.UserMessageAdded(queued))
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
                if (Compaction.isContextOverflow(e) && !overflowed) { overflowed = true; return null }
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

    /**
     * Gives this chat the current tool list (for example after an update added tools). The next
     * request misses the cache once, because the tool list is part of the prefix.
     */
    fun refreshTools() { if (toolsEnabled) store.saveTools(toolbox.definitions().toString()) }

    /** Set when the provider said the request was too long; the loop compacts and retries once. */
    private var overflowed = false

    /**
     * Compacts when the context passes the threshold (or [force] after an overflow).
     * Returns false only if the turn must stop (cancelled or the summary request failed hard).
     */
    private suspend fun compactIfNeeded(sessionId: String, model: String, token: CancelToken, emit: (AgentEvent) -> Unit, force: Boolean): Boolean {
        val messages = store.messages()
        val before = contextTokens(sessionId, messages)
        if (!force && before < compaction.thresholdTokens) return true

        // Step 2: trim oversized tool results; stop there if that's enough.
        val pruned = compaction.prune(messages)
        if (pruned != null && !force && compaction.estimate(pruned) < compaction.thresholdTokens) {
            store.replaceAll(pruned)
            emit(AgentEvent.Compacted(false, before, compaction.estimate(pruned)))
            return true
        }
        val base = pruned ?: messages
        val tail = compaction.tailStart(base) ?: return true

        // Step 3: summarise. Replay the history exactly as sent (cached prefix) plus one instruction.
        // After an overflow the full history is too long even to summarise, so start from the trimmed one.
        val request = (if (force) base else messages) + ChatMessage.user(Compaction.INSTRUCTION)
        val response = try {
            runInterruptible { llm.complete(sessionId, model, request, chatTools(), token) {} }
        } catch (e: LlmException) {
            if (token.cancelled) { emit(AgentEvent.Failed("Stopped.")); return false }
            emit(AgentEvent.Failed("Couldn't summarise the long conversation: ${e.message}. Start a new chat to continue."))
            return false
        }
        response.usage?.let { u -> onUsage(ledger.record("$sessionId:compact", u, model, requestId = response.requestId), response.rawUsage) }
        val summary = response.message.content?.takeIf { it.isNotBlank() }
            ?: run { emit(AgentEvent.Failed("The summary came back empty. Start a new chat to continue.")); return false }
        val rebuilt = compaction.rebuild(base, summary, tail)
        store.replaceAll(rebuilt)
        emit(AgentEvent.Compacted(true, before, compaction.estimate(rebuilt)))
        return true
    }

    /** Current context size: the last request's real token count plus an estimate for what came after it. */
    private fun contextTokens(sessionId: String, messages: List<ChatMessage>): Int {
        val last = ledger.turns(sessionId).lastOrNull() ?: return compaction.estimate(messages)
        val lastAssistant = messages.indexOfLast { it.role == "assistant" }
        val after = if (lastAssistant >= 0) messages.subList(lastAssistant + 1, messages.size) else emptyList()
        return (last.usage.inputTokens + last.usage.outputTokens).toInt() + compaction.estimate(after)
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
        /** Talk-only chats: a plain assistant, no tools. */
        fun talkSystemPrompt(): String = """
            You are OpenCrow, a helpful assistant chatting with the user on their Android phone. This chat has no
            tools: you can't read files, run commands or browse. Answer directly and clearly, in the user's
            language, with Markdown where it helps. Keep it concise unless asked for detail. No emoji.
        """.trimIndent()

        fun defaultSystemPrompt(projectName: String, github: Boolean = false, linux: Boolean = false, gpu: Boolean = false): String = ("""
            You are OpenCrow, a coding agent on the user's Android phone, working in the project "$projectName".
            Paths are relative to the project root.

            - Use read (not cat, sed, head or tail) to inspect files; use offset and limit for a range.
            - Read a file before editing it unless you just created or edited it. Prefer edit for targeted
              changes and apply_patch for changes across files or separated regions; give every hunk enough
              context to match one place. Use write only for new files or full rewrites.
            - Use grep (not shell grep) to search contents and glob (not find) to find files.
            - bash runs Android's toybox shell: no curl, wget, python, node or git, and no HTTPS. Check the
              [exit code: N] marker on every result; investigate failures before moving on.
            - web_fetch gets http(s) pages as text, or saves a file with save_to. read_image shows you an image.
            - HTML pages and games run inside OpenCrow: tell the user to tap Preview. Don't start a web server.
              Files a previewed page downloads land in the project's downloads/ folder (and the phone's Downloads).
            - present hands finished files (videos, images, documents, apps) to the user as cards they can open,
              share or save. Use it for deliverables instead of telling the user where to look.
            - To make a video: build the animation on one <canvas> in an HTML file, call record_html (you get a
              frame back to check it), fix it if needed, then present the video. Do it yourself; don't ask the
              user to record.
              Frames rendered by a script (e.g. Python in Linux) go into an MP4 with encode_video, the phone's
              hardware encoder, which is much faster than ffmpeg. Render frames on all CPU cores.
            - subagent hands a self-contained side task to a helper. create_plugin makes a reusable tool for
              later chats (a shell script; it can declare a download step).
            - Phone storage: if the user turned on storage access, absolute paths under /storage work
              (/storage/emulated/0, USB drives at /storage/<ID>). Writing outside the project asks first.

            Output costs far more than reading: make small edits instead of rewriting files, don't re-read
            what you just wrote, call independent tools together in one step, and skip plans and summaries
            the user didn't ask for. Be direct; when done, say what changed in a line or two. No emoji.
        """.trimIndent() + if (github) "\n\n" + """
            GitHub is connected (github_api, github_clone, github_push).
            - github_api calls the GitHub REST API, e.g. GET /repos/{owner}/{repo}/actions/runs, or
              POST /repos/{owner}/{repo}/actions/workflows/{file}/dispatches with {"ref":"main"} to run a workflow.
            - github_clone downloads a repository into the project; github_push commits project files to a branch.
            - Anything that changes GitHub asks the user first.
        """.trimIndent() else "") + if (linux) "\n\n" + """
            A real Linux environment is installed: the linux tool runs commands in Alpine Linux as root, with the
            project at /workspace. Install what a task needs with apk (ffmpeg, python3, nodejs npm, git, imagemagick,
            ...); packages stay installed. Prefer it over bash for anything beyond simple file commands.
            Linux has no GPU, so don't render on the CPU when the phone can do it: the `opencrow` command
            renders on the GPU and encodes with the hardware encoder (run `opencrow --help`):
              opencrow render page.html --seconds 13 --fps 30 --out renders/v.mp4   (canvas/WebGL/Three.js, with sound)
              opencrow shader fx.frag --size 1080x1920 --seconds 5 --out renders/fx.mp4   (GLSL, Shadertoy mainImage ok)
              opencrow encode 'frames/*.png' --fps 30 --audio sound.wav --out renders/v.mp4   (frames from any script)
            shader renders off-screen faster than real time, and --uniforms U.jsonl drives uniforms per frame
            from Python (e.g. joint positions; draw shapes as distance fields): prefer it for anything
            animated. render records a page in real time and needs OpenCrow on screen.
            GUI programs: the screen tool runs a virtual screen (Openbox) the user can watch in OpenCrow's Screen
            mode. Start windowed programs with screen launch (not the linux tool, which ends them when it returns),
            then screenshot, click and type to use or test them. Don't install desktop environments.
        """.trimIndent() + (if (gpu) "\n" + """
            GPU mode is on: OpenGL from any Linux program (up to 4.3 core, GLES 3) runs on the phone's GPU through
            OpenCrow's virgl driver; the environment is already set up. Render headless with EGL surfaceless
            (EGL_PLATFORM=surfaceless, e.g. moderngl.create_standalone_context(backend='egl')) or under xvfb-run.
            If GL misbehaves, run that command with GALLIUM_DRIVER=softpipe or unset LD_LIBRARY_PATH (CPU).
        """.trimIndent() else "") else ""
    }
}
