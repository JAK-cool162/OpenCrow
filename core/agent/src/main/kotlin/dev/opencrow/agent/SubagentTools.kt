package dev.opencrow.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Subagents, like DeepSeek Harness's subagent tool: the agent hands a self-contained task to
 * a helper agent with its own conversation, in the same project, and gets its final answer
 * back as the tool result.
 *
 * Cache: every subagent starts with the same system prompt and tool list, so that prefix is
 * cached across subagent runs; only the task text is new. Subagents can't start subagents.
 *
 * @param dir where subagent conversations are kept (one folder per run).
 * @param newAgent builds a helper agent for a conversation store and a session label.
 * @param onEvent progress of a running subagent (for the UI).
 */
class SubagentTools(
    private val dir: File,
    private val newAgent: (store: ConversationStore) -> Agent,
    private val onEvent: (description: String, event: AgentEvent) -> Unit = { _, _ -> },
) : ToolProvider {
    @Volatile private var running: Agent? = null

    override fun definitions(): List<JsonObject> = listOf(DEF)
    override fun handles(name: String) = name == "subagent"
    /** Starting a helper only delegates; its own tool calls still go through approval. */
    override fun isReadOnly(name: String, args: JsonObject) = true

    /** Stops the subagent that is running now, if any. */
    fun stop() { running?.stop() }

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        val description = args["description"]?.jsonPrimitive?.contentOrNull?.take(80) ?: "Subagent task"
        val task = args["prompt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return ToolResult("Error: missing 'prompt'", true)
        val n = (dir.listFiles()?.size ?: 0) + 1
        val store = ConversationStore(File(dir, "sub-$n"))
        val agent = newAgent(store)
        running = agent
        var failure: String? = null
        try {
            runBlocking {
                agent.send(task) { e ->
                    if (e is AgentEvent.Failed) failure = e.message
                    onEvent(description, e)
                }
            }
        } finally {
            running = null
        }
        val answer = store.messages().lastOrNull { it.role == "assistant" && !it.content.isNullOrBlank() }?.content
        val steps = store.messages().count { it.role == "assistant" }
        return when {
            answer != null && failure == null -> ToolResult(answer)
            answer != null -> ToolResult("$answer\n\n[subagent stopped early: $failure]")
            else -> ToolResult("Error: the subagent finished without an answer${failure?.let { " ($it)" } ?: ""} after $steps steps.", true)
        }
    }

    companion object {
        /** Same for every subagent, so its first request is mostly cache hits. */
        fun systemPrompt(projectName: String) = """
            You are a subagent of OpenCrow, a coding agent on the user's Android phone, working in the
            project "$projectName". Another agent gave you one task. Do it with your tools, then reply with a
            short, complete report of what you found or changed: that reply is all the other agent will see.
            The shell is Android toybox (no curl, wget, python, node or git); use web_fetch for the web.
            Prefer edit and apply_patch over rewriting files; use grep and glob to find things.
            Don't ask questions; make reasonable choices and say what you assumed. Don't use emoji.
        """.trimIndent()

        private val DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"subagent","description":"Hand a self-contained task to a helper agent that works in the same project with its own conversation and tools, then returns a report. Use it for research or side tasks that would clutter this conversation. Give it everything it needs in the prompt; it can't see this chat.","parameters":{"type":"object","properties":{"description":{"type":"string","description":"3-6 word summary shown to the user"},"prompt":{"type":"string","description":"The full task, with all context the helper needs"}},"required":["description","prompt"]}}}""",
            ).jsonObject
        }
    }
}
