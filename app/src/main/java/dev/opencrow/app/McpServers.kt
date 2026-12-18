package dev.opencrow.app

import android.content.Context
import dev.opencrow.agent.HttpTransport
import dev.opencrow.agent.McpClient
import dev.opencrow.agent.McpServerTools
import dev.opencrow.agent.StdioTransport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * An MCP server the user added: either a remote URL (optionally with a token, kept encrypted)
 * or a command such as `npx -y @modelcontextprotocol/server-memory`, run in the Linux
 * environment when it's installed, otherwise in Android's shell.
 */
data class McpServerConfig(val id: String, val url: String?, val command: String?, val enabled: Boolean = true) {
    val isRemote get() = url != null
}

class McpStore(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("mcp", Context.MODE_PRIVATE)

    fun load(): List<McpServerConfig> = runCatching {
        Json.parseToJsonElement(prefs.getString("list", "[]")!!).jsonArray.map { e ->
            val o = e.jsonObject
            McpServerConfig(
                id = o["id"]!!.jsonPrimitive.content,
                url = o["url"]?.jsonPrimitive?.contentOrNull,
                command = o["command"]?.jsonPrimitive?.contentOrNull,
                enabled = o["enabled"]?.jsonPrimitive?.contentOrNull != "false",
            )
        }
    }.getOrDefault(emptyList())

    fun save(list: List<McpServerConfig>) {
        prefs.edit().putString("list", buildJsonArray {
            list.forEach { s ->
                add(buildJsonObject {
                    put("id", s.id); s.url?.let { put("url", it) }; s.command?.let { put("command", it) }; put("enabled", s.enabled)
                })
            }
        }.toString()).apply()
    }

    fun token(id: String) = KeyVault(ctx, "mcp:$id")

    companion object {
        /** Server ids become part of tool names (mcp__<id>__<tool>): short, lowercase, safe. */
        fun cleanId(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_').take(20)
    }
}

/** Keeps one live connection per server (and per project for command servers) across chats. */
class McpManager(
    private val store: McpStore,
    private val linux: LinuxEnv,
    private val storage: () -> File?,
) {
    private val live = mutableMapOf<String, McpServerTools>()

    private fun key(s: McpServerConfig, project: File) = if (s.isRemote) "${s.id}|${s.url}" else "${s.id}|${s.command}|${project.path}"

    @Synchronized
    fun server(s: McpServerConfig, project: File): McpServerTools = live.getOrPut(key(s, project)) {
        McpServerTools(s.id) { McpClient(transport(s, project)) }
    }

    /** Tools of every enabled server, for a chat in [project]. */
    fun forProject(project: File): List<McpServerTools> = store.load().filter { it.enabled }.map { server(it, project) }

    private fun transport(s: McpServerConfig, project: File) = if (s.url != null) {
        val token = store.token(s.id).get()
        val headers = if (token.isNullOrBlank()) emptyMap()
        else mapOf("Authorization" to if (token.contains(' ')) token else "Bearer $token")
        HttpTransport(s.url, headers)
    } else {
        val cmd = s.command!!
        val process = if (linux.installed) linux.start(project, storage(), cmd)
        else ProcessBuilder("/system/bin/sh", "-c", cmd).directory(project.apply { mkdirs() }).start()
        StdioTransport(process)
    }

    /** Connects (if needed) and lists tools: the tool names, or the error. */
    fun test(s: McpServerConfig, project: File): Result<List<String>> {
        val srv = server(s, project)
        val tools = srv.tools()
        return if (tools.isEmpty() && srv.lastError != null) Result.failure(Exception(srv.lastError)) else Result.success(tools.map { it.name })
    }

    /** Stops a server's connections (after it's edited, disabled or removed). */
    @Synchronized
    fun close(id: String) {
        live.keys.filter { it.startsWith("$id|") }.forEach { live.remove(it)?.close() }
    }
}
