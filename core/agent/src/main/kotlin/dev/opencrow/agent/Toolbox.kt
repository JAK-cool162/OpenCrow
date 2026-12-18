package dev.opencrow.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A group of tools the agent can call (files, GitHub, plugins...). */
interface ToolProvider {
    /** Tool declarations in OpenAI function format. */
    fun definitions(): List<JsonObject>
    fun handles(name: String): Boolean
    /** Read-only calls run without asking the user. */
    fun isReadOnly(name: String, args: JsonObject): Boolean = false
    fun run(name: String, argumentsJson: String): ToolResult
}

/** Routes tool calls to providers. */
class Toolbox(private val providers: List<ToolProvider>) {
    fun definitions(): JsonArray = JsonArray(providers.flatMap { it.definitions() })

    fun isReadOnly(call: ToolCall): Boolean {
        val p = providers.firstOrNull { it.handles(call.function.name) } ?: return false
        val args = runCatching { AgentJson.parseToJsonElement(call.function.arguments).jsonObject }.getOrNull() ?: return false
        return p.isReadOnly(call.function.name, args)
    }

    fun run(call: ToolCall): ToolResult {
        val p = providers.firstOrNull { it.handles(call.function.name) }
            ?: return ToolResult("Error: the tool '${call.function.name}' isn't available any more.", isError = true)
        return p.run(call.function.name, call.function.arguments)
    }
}

/** Name of a tool declaration. */
internal fun JsonObject.toolName(): String? =
    (this["function"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull

/**
 * The first tool set (read_file, write_file, edit_file, list_dir, search, run_shell). Not offered
 * to new chats any more ([CodingTools] replaced it), but still runs for chats that started with it.
 */
class LegacyWorkspaceTools(private val workspace: Workspace) : ToolProvider {
    private val names = Workspace.DEFINITIONS.mapNotNull { it.jsonObject.toolName() }.toSet()
    override fun definitions() = emptyList<JsonObject>()
    override fun handles(name: String) = name in names
    override fun isReadOnly(name: String, args: JsonObject) = name in Workspace.READ_ONLY
    override fun run(name: String, argumentsJson: String) = workspace.run(name, argumentsJson)
}
