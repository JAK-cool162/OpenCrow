package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `present`, as in DeepSeek Harness: the agent declares finished files as deliverables and the
 * app shows them as cards (open, share, save) under the answer. Only checks the files exist;
 * the app renders them from the call's arguments.
 */
class PresentTools(private val workspace: Workspace) : ToolProvider {
    override fun definitions(): List<JsonObject> = listOf(DEF)
    override fun handles(name: String) = name == "present"
    override fun isReadOnly(name: String, args: JsonObject) = true

    override fun run(name: String, argumentsJson: String): ToolResult {
        val files = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject["files"]!!.jsonArray }
            .getOrElse { return ToolResult("Error: 'files' must be a list of {path, description}", true) }
        if (files.isEmpty()) return ToolResult("Error: no files given", true)
        if (files.size > 4) return ToolResult("Error: at most 4 files per call", true)
        val shown = mutableListOf<String>()
        for (f in files) {
            val path = runCatching { f.jsonObject["path"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                ?: return ToolResult("Error: every file needs a path", true)
            val file = try { workspace.resolve(path) } catch (e: Exception) { return ToolResult("Error: ${e.message}", true) }
            if (!file.isFile) return ToolResult("Error: $path isn't an existing file", true)
            shown += "${workspace.display(file)} (${file.length()} bytes)"
        }
        return ToolResult("Shown to the user as files they can open, share or save:\n" + shown.joinToString("\n"))
    }

    companion object {
        private val DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"present","description":"Declare existing files as final deliverables for the user: they appear as cards under your answer that the user can open, share or save to Downloads (videos, images, documents, apps, archives...). Call it once the files are final. Use it when the user needs a separate file; prefer your answer text when that suffices.","parameters":{"type":"object","properties":{"files":{"type":"array","description":"Usually the 1-2 most important deliverables; at most 4 per call.","items":{"type":"object","additionalProperties":false,"properties":{"path":{"type":"string","description":"Path of an existing file, relative to the project."},"description":{"type":"string","description":"Brief description for the user."}},"required":["path"]}}},"required":["files"]}}}""",
            ).jsonObject
        }
    }
}
