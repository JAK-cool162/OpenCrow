package dev.opencrow.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.Base64
import java.util.zip.ZipInputStream

/**
 * Plugins: tools the agent builds (or installs) for itself. Each plugin is a folder:
 *
 *     plugins/<name>/plugin.json   {"name", "description", "parameters": <JSON schema>,
 *                                   "runtime": "linux" | "shell", "command": "python3 main.py",
 *                                   "setup": "apk add py3-pillow", "timeout": 300,
 *                                   "download": {"url", "to"}}
 *     plugins/<name>/...           any files: main.py, run.sh, data...
 *     plugins/<name>/disabled      present when the user turned it off
 *
 * Runtimes: "linux" runs `command` in the Linux environment (Python, Node, anything apk has;
 * `setup` runs once first), with the project at /workspace and the plugin folder at
 * $OPENCROW_PLUGIN_DIR. "shell" runs run.sh in Android's shell (the original kind; no network).
 * Arguments arrive as OPENCROW_ARGS (JSON) and ARG_<NAME> variables. Output lines
 * `@image <path>` attach that image to the result.
 *
 * New plugins are usable at once through `use_plugin` (always offered, so the chat's frozen tool
 * list and its cache stay intact); new chats also get each plugin as its own tool.
 */
class PluginTools(
    private val dir: File,
    private val workspace: Workspace,
    /** Runs a command in Linux (cwd /workspace) with extra environment variables; null when Linux isn't installed. */
    private val linux: ((command: String, env: Map<String, String>, timeoutSeconds: Int) -> ToolResult)? = null,
    /** Where [dir] appears inside Linux. */
    private val guestDir: String = "/opt/opencrow-plugins",
) : ToolProvider {

    data class Plugin(
        val name: String,
        val description: String,
        val parameters: JsonObject,
        val folder: File,
        val enabled: Boolean,
        /** Optional download step: {"url": template, "to": template}. */
        val download: JsonObject? = null,
        val runtime: String = "shell",
        val command: String? = null,
        val setup: String? = null,
        val timeout: Int = 120,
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
                runtime = meta.str("runtime") ?: "shell",
                command = meta.str("command"),
                setup = meta.str("setup"),
                timeout = (meta["timeout"]?.jsonPrimitive?.intOrNull ?: 120).coerceIn(5, 1800),
            )
        }.getOrNull()
    }

    fun setEnabled(name: String, enabled: Boolean) {
        val marker = File(File(dir, name), "disabled")
        if (enabled) marker.delete() else marker.writeText("")
    }

    fun delete(name: String) { File(dir, name).takeIf { it.parentFile == dir }?.deleteRecursively() }

    override fun definitions(): List<JsonObject> = listOf(CREATE_DEF, USE_DEF, PLUGINS_DEF, INSTALL_DEF) + list().filter { it.enabled }.map { p ->
        buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", p.name)
                put("description", "[plugin] " + p.description)
                put("parameters", p.parameters)
            })
        }
    }

    override fun handles(name: String) = name in OWN || File(File(dir, name), "plugin.json").exists()

    override fun isReadOnly(name: String, args: JsonObject) = name == "plugins"

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        return when (name) {
            "create_plugin" -> create(args)
            "use_plugin" -> {
                val target = args.str("name") ?: return ToolResult("Error: missing 'name' (see the plugins tool)", true)
                runPlugin(target, (args["arguments"] as? JsonObject) ?: JsonObject(emptyMap()))
            }
            "plugins" -> describe(args.str("name"))
            "install_plugin" -> install(args)
            else -> runPlugin(name, args)
        }
    }

    // ---------- create ----------

    private fun create(args: JsonObject): ToolResult {
        val name = args.str("name") ?: return ToolResult("Error: missing 'name'", true)
        if (!NAME.matches(name)) return ToolResult("Error: name must be lowercase letters, digits and underscores (2-40), starting with a letter", true)
        if (name in RESERVED) return ToolResult("Error: '$name' is a built-in tool name", true)
        val description = args.str("description")?.takeIf { it.isNotBlank() } ?: return ToolResult("Error: missing 'description'", true)
        val runtime = args.str("runtime") ?: if (args.str("command") != null) "linux" else "shell"
        if (runtime !in setOf("shell", "linux")) return ToolResult("Error: runtime must be \"linux\" or \"shell\"", true)
        val script = args.str("script")?.takeIf { it.isNotBlank() }
        val files = (args["files"] as? JsonObject).orEmpty()
        val command = args.str("command") ?: if (runtime == "linux" && script != null) "sh run.sh" else null
        if (runtime == "linux" && command == null) return ToolResult("Error: a linux plugin needs 'command' (e.g. \"python3 main.py\") or a 'script'", true)
        if (runtime == "shell" && script == null) return ToolResult("Error: a shell plugin needs 'script'", true)
        val params = (args["parameters"] as? JsonObject) ?: EMPTY_PARAMS
        if (params.str("type") != "object") return ToolResult("Error: parameters must be a JSON schema with \"type\": \"object\"", true)
        val folder = File(dir, name)
        val overwrite = args["overwrite"]?.jsonPrimitive?.booleanOrNull == true
        if (folder.exists() && !overwrite) return ToolResult("Error: a plugin named '$name' exists; set overwrite to update it", true)
        val download = args["download"] as? JsonObject
        if (download != null && (download.str("url").isNullOrBlank() || download.str("to").isNullOrBlank())) {
            return ToolResult("Error: download needs both \"url\" and \"to\"", true)
        }
        // Files land inside the plugin folder only.
        for (path in files.keys) {
            val f = File(folder, path).canonicalFile
            if (!f.path.startsWith(folder.canonicalPath + File.separator)) return ToolResult("Error: file path '$path' leaves the plugin folder", true)
        }
        folder.mkdirs()
        files.forEach { (path, content) ->
            File(folder, path).apply { parentFile?.mkdirs(); writeText((content as? JsonPrimitive)?.contentOrNull.orEmpty().replace("\r\n", "\n")) }
        }
        if (script != null) File(folder, "run.sh").apply { writeText(script.replace("\r\n", "\n")); setExecutable(true) }
        File(folder, "plugin.json").writeText(buildJsonObject {
            put("name", name); put("description", description); put("parameters", params)
            put("runtime", runtime)
            command?.let { put("command", it) }
            args.str("setup")?.takeIf { it.isNotBlank() }?.let { put("setup", it) }
            args["timeout"]?.jsonPrimitive?.intOrNull?.let { put("timeout", it.coerceIn(5, 1800)) }
            if (download != null) put("download", download)
        }.toString())
        File(folder, "disabled").delete()
        File(folder, ".setup-done").delete()
        val note = if (runtime == "linux" && linux == null) " Note: Linux isn't installed, so it can't run until the user installs it in Settings." else ""
        return ToolResult("${if (overwrite) "Updated" else "Installed"} plugin '$name'. Run it now with use_plugin; new chats also get it as its own tool.$note")
    }

    // ---------- install from GitHub or a zip ----------

    private fun install(args: JsonObject): ToolResult {
        val source = args.str("source") ?: return ToolResult("Error: missing 'source' (GitHub owner/repo, a GitHub URL, or a .zip URL)", true)
        val url = zipUrl(source) ?: return ToolResult("Error: can't use '$source'; give owner/repo, a github.com URL or a .zip URL", true)
        val tmp = File.createTempFile("plugin", ".zip")
        try {
            Http.download(url, tmp, maxBytes = 30L * 1024 * 1024)
            val unpacked = File(tmp.parentFile, tmp.nameWithoutExtension + "-x").apply { deleteRecursively(); mkdirs() }
            try {
                unzip(tmp, unpacked)
                val subpath = args.str("path")?.trim('/')
                val metas = unpacked.walkTopDown().filter { it.name == "plugin.json" }.toList()
                val meta = (if (subpath != null) metas.filter { it.parentFile.path.endsWith("/$subpath") } else metas).minByOrNull { it.path.length }
                    ?: return ToolResult("Error: no plugin.json found${subpath?.let { " in $it" }.orEmpty()}", true)
                val json = AgentJson.parseToJsonElement(meta.readText()).jsonObject
                val name = args.str("name") ?: json.str("name") ?: meta.parentFile.name
                if (!NAME.matches(name) || name in RESERVED) return ToolResult("Error: '$name' isn't a usable plugin name", true)
                val folder = File(dir, name)
                if (folder.exists() && args["overwrite"]?.jsonPrimitive?.booleanOrNull != true) return ToolResult("Error: '$name' is already installed; set overwrite to replace it", true)
                folder.deleteRecursively()
                meta.parentFile.copyRecursively(folder)
                // Keep the name it was installed under.
                File(folder, "plugin.json").writeText(JsonObject(json + ("name" to JsonPrimitive(name))).toString())
                return ToolResult("Installed plugin '$name' from $source: ${json.str("description").orEmpty()}\nRun it with use_plugin.")
            } finally { unpacked.deleteRecursively() }
        } catch (e: Exception) {
            return ToolResult("Error: install failed: ${e.message}", true)
        } finally { tmp.delete() }
    }

    private fun zipUrl(s: String): String? {
        val t = s.trim().removeSuffix("/").removeSuffix(".git")
        Regex("^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$").matchEntire(t)?.let { return "https://api.github.com/repos/${it.groupValues[1]}/${it.groupValues[2]}/zipball" }
        Regex("^https://github\\.com/([^/]+)/([^/]+)(?:/tree/([^/]+).*)?$").matchEntire(t)?.let {
            val ref = it.groupValues[3]
            return "https://api.github.com/repos/${it.groupValues[1]}/${it.groupValues[2]}/zipball" + if (ref.isNotEmpty()) "/$ref" else ""
        }
        return t.takeIf { it.startsWith("https://") && it.endsWith(".zip") }
    }

    private fun unzip(zip: File, to: File) {
        val root = to.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = File(to, e.name).canonicalFile
                if (!f.path.startsWith(root)) continue
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
            }
        }
    }

    // ---------- list ----------

    private fun describe(name: String?): ToolResult {
        val all = list()
        if (name == null) {
            if (all.isEmpty()) return ToolResult("No plugins installed. Make one with create_plugin or install one with install_plugin.")
            return ToolResult(all.joinToString("\n\n") { p ->
                "${p.name}${if (!p.enabled) " (turned off)" else ""} [${p.runtime}]: ${p.description}\nparameters: ${p.parameters}"
            } + "\n\nRun one with use_plugin {\"name\": ..., \"arguments\": {...}}.")
        }
        val p = all.firstOrNull { it.name == name } ?: return ToolResult("Error: no plugin named '$name'", true)
        val files = p.folder.walkTopDown().filter { it.isFile && it.name != "disabled" && !it.name.startsWith(".") }
            .map { it.relativeTo(p.folder).path to it.length() }.toList()
        return ToolResult(buildString {
            appendLine("${p.name} [${p.runtime}]${if (!p.enabled) " (turned off)" else ""}: ${p.description}")
            appendLine("parameters: ${p.parameters}")
            p.command?.let { appendLine("command: $it") }
            p.setup?.let { appendLine("setup: $it") }
            appendLine("folder: ${if (p.runtime == "linux") "$guestDir/${p.name}" else p.folder.path}")
            appendLine("files:")
            files.forEach { (f, size) -> appendLine("  $f ($size bytes)") }
        }.trimEnd())
    }

    // ---------- run ----------

    private fun runPlugin(name: String, args: JsonObject): ToolResult {
        val p = list().firstOrNull { it.name == name } ?: return ToolResult("Error: plugin '$name' isn't installed (see the plugins tool)", true)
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
        val argVars = buildMap {
            put("OPENCROW_ARGS", args.toString())
            args.forEach { (k, v) ->
                if (v is JsonPrimitive) put("ARG_" + k.uppercase().replace(Regex("[^A-Z0-9_]"), "_"), v.contentOrNull.orEmpty())
            }
        }
        val result = if (p.runtime == "linux") {
            val run = linux ?: return ToolResult("Error: plugin '$name' runs in Linux, which isn't installed. Ask the user to install it in Settings.", true)
            val pdir = "$guestDir/${p.name}"
            if (p.setup != null && !File(p.folder, ".setup-done").exists()) {
                val s = run("cd \"$pdir\" && ${p.setup}", argVars, 900)
                if (s.isError) return ToolResult("Error: plugin setup failed:\n${s.text}", true)
                File(p.folder, ".setup-done").writeText("")
            }
            val env = argVars + mapOf("OPENCROW_PLUGIN_DIR" to pdir) + (downloaded?.let { mapOf("DOWNLOADED" to "/workspace/" + File(it).relativeTo(workspace.root).path) } ?: emptyMap())
            // The command runs in the project (/workspace); words naming the plugin's own files
            // (e.g. "python3 main.py") are pointed at the plugin folder.
            val command = p.command!!.split(' ').joinToString(" ") { w ->
                if (w.isNotEmpty() && !w.startsWith("/") && !w.startsWith("-") && !w.contains('$') && File(p.folder, w).isFile) "\"$pdir/$w\"" else w
            }
            run(command, env, p.timeout)
        } else {
            val env = argVars + buildMap {
                downloaded?.let { put("DOWNLOADED", it) }
                put("OPENCROW_PROJECT", workspace.root.path)
                put("OPENCROW_PLUGIN_DIR", p.folder.path)
            }
            workspace.runShell("sh \"${p.script.path}\"", p.timeout, env)
        }
        return withImages(result)
    }

    /** Output lines `@image <path>` attach that image (project-relative or /workspace/...). */
    private fun withImages(r: ToolResult): ToolResult {
        val lines = r.text.lines()
        val marks = lines.filter { it.startsWith("@image ") }
        if (marks.isEmpty()) return r
        val images = marks.take(4).mapNotNull { m ->
            val p = m.removePrefix("@image ").trim().let { if (it.startsWith("/workspace/")) it.removePrefix("/workspace/") else it }
            val f = runCatching { workspace.resolve(p) }.getOrNull()?.takeIf { it.isFile && it.length() < 8_000_000 } ?: return@mapNotNull null
            val mime = when (f.extension.lowercase()) { "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"; "gif" -> "image/gif"; else -> "image/png" }
            "data:$mime;base64," + Base64.getEncoder().encodeToString(f.readBytes())
        }
        return ToolResult(lines.filterNot { it.startsWith("@image ") }.joinToString("\n"), r.isError, (r.images.orEmpty() + images).ifEmpty { null })
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject?.orEmpty() = this ?: JsonObject(emptyMap())

    companion object {
        private val NAME = Regex("[a-z][a-z0-9_]{1,39}")
        private val EMPTY_PARAMS = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { }) }
        private val OWN = setOf("create_plugin", "use_plugin", "plugins", "install_plugin")
        val RESERVED = setOf("read_file", "write_file", "edit_file", "list_dir", "search", "run_shell", "fetch", "view_image", "web_fetch", "read_image", "subagent", "present", "record_html", "linux", "encode_video") +
            OWN + GitHubTools.NAMES + CodingTools.NAMES

        private fun def(json: String): JsonObject = AgentJson.parseToJsonElement(json).jsonObject

        private val CREATE_DEF: JsonObject by lazy {
            def("""{"type":"function","function":{"name":"create_plugin","description":"Create or update (overwrite) a reusable tool for yourself. Prefer runtime \"linux\": any language (python3, node, sh...) with network access; 'setup' runs once first (e.g. \"apk add py3-pillow\"). It runs with the project as the working directory (/workspace) and gets OPENCROW_ARGS (JSON), ARG_<NAME> variables and OPENCROW_PLUGIN_DIR (its own folder, for its files). Output lines '@image <path>' attach an image to the result. Runtime \"shell\" is Android's limited shell (no network). Usable at once with use_plugin; new chats also get it as its own tool. The user approves it.","parameters":{"type":"object","properties":{"name":{"type":"string","description":"Tool name: lowercase letters, digits, underscores"},"description":{"type":"string","description":"What the tool does and when to use it"},"parameters":{"type":"object","description":"JSON schema of the arguments, with type object"},"runtime":{"type":"string","enum":["linux","shell"]},"command":{"type":"string","description":"linux: command to run, e.g. \"python3 \"${'$'}OPENCROW_PLUGIN_DIR/main.py\"\""},"files":{"type":"object","description":"Files to write into the plugin folder: {\"main.py\": \"...\"}"},"script":{"type":"string","description":"Shortcut: the content of run.sh (shell runtime, or linux with no command)"},"setup":{"type":"string","description":"linux: one-time setup command, e.g. \"apk add py3-requests\""},"timeout":{"type":"integer","description":"Seconds (default 120, max 1800)"},"download":{"type":"object","description":"Optional: {\"url\":..., \"to\":...} with {arg} placeholders; downloaded before the run, path in DOWNLOADED"},"overwrite":{"type":"boolean","description":"Replace an existing plugin (to update it)"}},"required":["name","description"]}}}""")
        }
        private val USE_DEF: JsonObject by lazy {
            def("""{"type":"function","function":{"name":"use_plugin","description":"Run an installed plugin by name, including ones created or installed in this chat. See the plugins tool for names and parameters.","parameters":{"type":"object","properties":{"name":{"type":"string"},"arguments":{"type":"object","description":"The plugin's arguments"}},"required":["name"]}}}""")
        }
        private val PLUGINS_DEF: JsonObject by lazy {
            def("""{"type":"function","function":{"name":"plugins","description":"List installed plugins with their parameters, or with 'name' show one plugin's details and files (to read or improve it).","parameters":{"type":"object","properties":{"name":{"type":"string"}}}}}""")
        }
        private val INSTALL_DEF: JsonObject by lazy {
            def("""{"type":"function","function":{"name":"install_plugin","description":"Install a plugin from GitHub (owner/repo or a github.com URL, optionally /tree/<branch>) or a .zip URL. The archive must contain a folder with plugin.json. The user approves it.","parameters":{"type":"object","properties":{"source":{"type":"string"},"path":{"type":"string","description":"Folder inside the repo holding plugin.json, if there are several"},"name":{"type":"string","description":"Install under this name"},"overwrite":{"type":"boolean"}},"required":["source"]}}}""")
        }
    }
}
