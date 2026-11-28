package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * `linux`: runs a command in the app's Alpine Linux environment (through proot, as root),
 * where the agent can `apk add` whatever a task needs: ffmpeg, python3, nodejs, git...
 * Only offered to chats started after the environment is installed.
 *
 * @param run runs a shell command inside Linux with a timeout (seconds) and optional working
 *   directory (a path inside Linux); returns the output and exit code like bash does.
 */
class LinuxTools(private val run: (command: String, timeoutSeconds: Int, workdir: String?) -> ToolResult) : ToolProvider {
    override fun definitions(): List<JsonObject> = listOf(DEF)
    override fun handles(name: String) = name == "linux"

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        val command = args["command"]?.jsonPrimitive?.contentOrNull ?: return ToolResult("Error: missing 'command'", true)
        val timeoutMs = (args["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 300_000L).coerceIn(1_000L, 1_800_000L)
        return run(command, (timeoutMs / 1000).toInt(), args["workdir"]?.jsonPrimitive?.contentOrNull)
    }

    companion object {
        private val DEF: JsonObject by lazy {
            AgentJson.parseToJsonElement(
                """{"type":"function","function":{"name":"linux","description":"Run a command in a real Linux shell (Alpine Linux, you are root). Install what a task needs with apk, e.g. `apk add ffmpeg`, `apk add python3 py3-pip`, `apk add nodejs npm`, `apk add git`; installed packages stay for later. The project is at /workspace (the default working directory); phone storage is at /storage when the user allowed it. Check the [exit code: N] marker on every result. The user watches output live, so for long jobs (renders, builds) print progress and don't pipe the whole run into tail or head.","parameters":{"type":"object","properties":{"description":{"type":"string","description":"What the command does, 5-10 words (shown to the user)."},"command":{"type":"string","description":"Shell command (sh)."},"timeoutMs":{"type":"number","description":"Timeout in milliseconds (default 300000, max 1800000; package installs and builds can be slow)."},"workdir":{"type":"string","description":"Working directory inside Linux; defaults to /workspace."}},"required":["description","command"]}}}""",
            ).jsonObject
        }
    }
}
