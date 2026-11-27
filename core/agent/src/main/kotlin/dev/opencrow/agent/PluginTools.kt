package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * Plugins: tools the agent builds for itself, like DeepSeek Harness's plugin packages
 * but small. Each plugin is a folder:
 *
 *     plugins/<name>/plugin.json   {"name", "description", "parameters": <JSON schema>}
 *     plugins/<name>/run.sh        the script; runs in the project folder
 *     plugins/<name>/disabled      present when the user turned it off
 *
 * The script receives the call's arguments as OPENCROW_ARGS (JSON) and, for simple
 * values, as ARG_<NAME> variables. Because the phone's shell has no network access, a
 * plugin can declare `"download": {"url": "...", "to": "..."}` ({arg} placeholders allowed):
 * the app downloads the file first and passes its path as DOWNLOADED. `create_plugin` installs a new one (after the user
 * approves the script); it appears in chats started afterwards, because a chat's tool
 * list is frozen to keep the prompt cache warm.
 */
class PluginTools(private val dir: File, private val workspace: Workspace) : ToolProvider {

    data class Plugin(
        val name: String,
        val description: String,
        val parameters: JsonObject,
        val folder: File,
        val enabled: Boolean,
        /** Optional download step: {"url": template, "to": template}. */
        val download: JsonObject? = null,
    ) {
        val script: File get() = File(folder, "run.sh")
    }

    init { dir.mkdirs() }

    fun list(): List<Plugin> = dir.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.mapNotNull { f ->
        runCatching {
            val meta = AgentJson.parseToJsonElement(File(f, "plugin.json").readText()).jsonObject
            Plugin(
                name = meta.str("name") ?: f.name,
                description = meta.str("description").orEmpty(),
                parameters = (meta["parameters"] as? JsonObject) ?: EMPTY_PARAMS,
                folder = f,
                enabled = !File(f, "disabled").exists(),
                download = meta["download"] as? JsonObject,
            )
        }.getOrNull()
    }

    fun setEnabled(name: String, enabled: Boolean) {
        val marker = File(File(dir, name), "disabled")
        if (enabled) marker.delete() else marker.writeText("")
    }

    fun delete(name: String) { File(dir, name).takeIf { it.parentFile == dir }?.deleteRecursively() }

    override fun definitions(): List<JsonObject> = listOf(CREATE_DEF) + list().filter { it.enabled }.map { p ->
        buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", p.name)
                put("description", "[plugin] " + p.description)
                put("parameters", p.parameters)
            })
        }
    }

    override fun handles(name: String) = name == "create_plugin" || File(File(dir, name), "plugin.json").exists()

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        return if (name == "create_plugin") create(args) else runPlugin(name, args)
    }

    private fun create(args: JsonObject): ToolResult {
        val name = args.str("name") ?: return ToolResult("Error: missing 'name'", true)
        if (!NAME.matches(name)) return ToolResult("Error: name must be lowercase letters, digits and underscores (2-40), starting with a letter", true)
        if (name in RESERVED) return ToolResult("Error: '$name' is a built-in tool name", true)
        val description = args.str("description")?.takeIf { it.isNotBlank() } ?: return ToolResult("Error: missing 'description'", true)
        val script = args.str("script")?.takeIf { it.isNotBlank() } ?: return ToolResult("Error: missing 'script'", true)
        val params = (args["parameters"] as? JsonObject) ?: EMPTY_PARAMS
        if (params.str("type") != "object") return ToolResult("Error: parameters must be a JSON schema with \"type\": \"object\"", true)
        val folder = File(dir, name)
        val overwrite = args["overwrite"]?.jsonPrimitive?.booleanOrNull == true
        if (folder.exists() && !overwrite) return ToolResult("Error: a plugin named '$name' exists; set overwrite to replace it", true)
        folder.mkdirs()
        val download = args["download"] as? JsonObject
        if (download != null && (download.str("url").isNullOrBlank() || download.str("to").isNullOrBlank())) {
            return ToolResult("Error: download needs both \"url\" and \"to\"", true)
        }
        File(folder, "plugin.json").writeText(buildJsonObject {
            put("name", name); put("description", description); put("parameters", params)
            if (download != null) put("download", download)
        }.toString())
        File(folder, "run.sh").apply { writeText(script.replace("\r\n", "\n")); setExecutable(true) }
        File(folder, "disabled").delete()
        return ToolResult("Installed plugin '$name'. It will be available as a tool in new chats. Test it now with run_shell if needed: sh ${File(folder, "run.sh").path}")
    }

    private fun runPlugin(name: String, args: JsonObject): ToolResult {
        val p = list().firstOrNull { it.name == name } ?: return ToolResult("Error: plugin '$name' is no longer installed", true)
        if (!p.enabled) return ToolResult("Error: plugin '$name' is turned off in Settings", true)
        var downloaded: String? = null
        p.download?.let { d ->
            fun fill(t: String) = Regex("\\{([A-Za-z0-9_]+)}").replace(t) { m -> (args[m.groupValues[1]] as? JsonPrimitive)?.contentOrNull.orEmpty() }
            val url = fill(d.str("url").orEmpty())
            val to = workspace.resolve(fill(d.str("to").orEmpty()))
            try {
                Http.download(url, to)
            } catch (e: Exception) {
                return ToolResult("Error: download step failed: ${e.message}", true)
            }
            downloaded = to.path
        }
        val env = buildMap {
            downloaded?.let { put("DOWNLOADED", it) }
            put("OPENCROW_ARGS", args.toString())
            put("OPENCROW_PROJECT", workspace.root.path)
            put("OPENCROW_PLUGIN_DIR", p.folder.path)
            args.forEach { (k, v) ->
                if (v is JsonPrimitive) put("ARG_" + k.uppercase().replace(Regex("[^A-Z0-9_]"), "_"), v.contentOrNull.orEmpty())
            }
        }
        return workspace.runShell("sh \"${p.script.path}\"", 120, env)
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        private val NAME = Regex("[a-z][a-z0-9_]{1,39}")
        private val EMPTY_PARAMS = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { }) }
        val RESERVED = setOf("read_file", "write_file", "edit_file", "list_dir", "search", "run_shell", "create_plugin", "fetch", "view_image", "web_fetch", "read_image", "subagent", "present", "record_html", "linux") + GitHubTools.NAMES + CodingTools.NAMES

        private val CREATE_DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"create_plugin","description":"Create a reusable tool (plugin) for future chats: a shell script plus declared parameters. The script runs in the project folder and gets the arguments as OPENCROW_ARGS (JSON) and ARG_<NAME> variables. Asks the user to approve the script. Available in new chats.","parameters":{"type":"object","properties":{"name":{"type":"string","description":"Tool name: lowercase letters, digits, underscores"},"description":{"type":"string","description":"What the tool does, for the model"},"parameters":{"type":"object","description":"JSON schema of the arguments, with type object"},"script":{"type":"string","description":"POSIX sh script (Android toybox: no curl/wget/https)"},"download":{"type":"object","description":"Optional: {\"url\":..., \"to\":...} with {arg} placeholders; the app downloads it before the script runs and sets DOWNLOADED"},"overwrite":{"type":"boolean"}},"required":["name","description","script"]}}}""",
            ).jsonObject
        }
    }
}
