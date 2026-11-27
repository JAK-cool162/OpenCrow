package dev.opencrow.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.TimeUnit

/** Result text the model sees for one tool call. */
data class ToolResult(val text: String, val isError: Boolean = false, val images: List<String>? = null)

/**
 * The agent's tools, confined to one workspace directory.
 *
 * Cache rule: the tool list is a constant. It never changes between requests, so it
 * stays part of the cached prefix. All output is cut to fixed limits the same way
 * every time.
 */
class Workspace(
    root: File,
    private val shell: List<String> = defaultShell(),
    /** Extra folders the user allowed (e.g. /storage for phone storage and USB drives). Read on every call. */
    private val extraRoots: () -> List<File> = { emptyList() },
) {
    val root: File = root.canonicalFile.also { it.mkdirs() }

    fun run(name: String, argumentsJson: String): ToolResult {
        val args = try {
            AgentJson.parseToJsonElement(argumentsJson).jsonObject
        } catch (e: Exception) {
            return ToolResult("Error: arguments are not valid JSON: ${e.message}", true)
        }
        return try {
            when (name) {
                "read_file" -> readFile(args.str("path"), args.int("offset") ?: 1, args.int("limit") ?: 2000)
                "write_file" -> writeFile(args.str("path"), args.str("content"))
                "edit_file" -> editFile(args.str("path"), args.str("old_string"), args.str("new_string"), args.bool("replace_all") ?: false)
                "list_dir" -> listDir(args.optStr("path") ?: ".")
                "search" -> search(args.str("pattern"), args.optStr("path") ?: ".")
                "run_shell" -> runShell(args.str("command"), (args.int("timeout_seconds") ?: 120).coerceIn(1, 600))
                else -> ToolResult("Error: unknown tool '$name'", true)
            }
        } catch (e: ToolError) {
            ToolResult("Error: ${e.message}", true)
        } catch (e: Exception) {
            ToolResult("Error: ${e::class.simpleName}: ${e.message}", true)
        }
    }

    /** Resolves a model-supplied path; refuses anything outside the project and the allowed extra roots. */
    fun resolve(path: String): File {
        val f = (if (File(path).isAbsolute) File(path) else File(root, path)).canonicalFile
        if (isUnder(f, root)) return f
        if (extraRoots().any { isUnder(f, it.canonicalFile) }) return f
        throw ToolError("path is outside the project: $path (storage access is off or the path is not under /storage)")
    }

    /** True when [path] (relative or absolute) points inside the project folder. */
    fun isInsideProject(path: String): Boolean =
        runCatching { isUnder((if (File(path).isAbsolute) File(path) else File(root, path)).canonicalFile, root) }.getOrDefault(false)

    private fun isUnder(f: File, dir: File) = f == dir || f.path.startsWith(dir.path.trimEnd(File.separatorChar) + File.separator)

    /** How a file is shown to the model: relative inside the project, absolute outside. */
    fun display(f: File): String = rel(f)

    private fun rel(f: File): String = when {
        f == root -> "."
        isUnder(f, root) -> f.relativeTo(root).path
        else -> f.path
    }

    private fun readFile(path: String, offset: Int, limit: Int): ToolResult {
        val f = resolve(path)
        if (!f.isFile) throw ToolError("not a file: $path")
        if (f.length() > MAX_READ_BYTES) throw ToolError("file is ${f.length()} bytes; read it with offset/limit or search instead")
        val lines = f.readLines()
        val start = (offset - 1).coerceAtLeast(0)
        val slice = lines.drop(start).take(limit.coerceIn(1, 5000))
        val body = slice.mapIndexed { i, l -> "${start + i + 1}\t$l" }.joinToString("\n")
        val more = if (start + slice.size < lines.size) "\n[${lines.size - start - slice.size} more lines; use offset=${start + slice.size + 1}]" else ""
        return ToolResult(cap(body.ifEmpty { "(empty file)" }) + more)
    }

    private fun writeFile(path: String, content: String): ToolResult {
        val f = resolve(path)
        f.parentFile?.mkdirs()
        val existed = f.exists()
        f.writeText(content)
        return ToolResult("${if (existed) "Overwrote" else "Created"} ${rel(f)} (${content.lines().size} lines)")
    }

    private fun editFile(path: String, old: String, new: String, all: Boolean): ToolResult {
        val f = resolve(path)
        if (!f.isFile) throw ToolError("not a file: $path")
        if (old.isEmpty()) throw ToolError("old_string is empty")
        val text = f.readText()
        val count = text.windowedCount(old)
        if (count == 0) throw ToolError("old_string not found in $path")
        if (count > 1 && !all) throw ToolError("old_string occurs $count times in $path; add more context or set replace_all")
        f.writeText(if (all) text.replace(old, new) else text.replaceFirst(old, new))
        return ToolResult("Edited ${rel(f)} ($count replacement${if (count > 1) "s" else ""})")
    }

    private fun listDir(path: String): ToolResult {
        val d = resolve(path)
        if (!d.isDirectory) throw ToolError("not a directory: $path")
        val entries = d.listFiles().orEmpty().sortedBy { it.name }
        if (entries.isEmpty()) return ToolResult("(empty directory)")
        val shown = entries.take(MAX_LIST).joinToString("\n") { if (it.isDirectory) "${it.name}/" else "${it.name}  (${it.length()} B)" }
        return ToolResult(shown + if (entries.size > MAX_LIST) "\n[${entries.size - MAX_LIST} more entries]" else "")
    }

    private fun search(pattern: String, path: String): ToolResult {
        val regex = try { Regex(pattern) } catch (e: Exception) { throw ToolError("invalid regex: ${e.message}") }
        val start = resolve(path)
        val hits = mutableListOf<String>()
        start.walkTopDown()
            .onEnter { it.name !in SKIP_DIRS }
            .filter { it.isFile && it.length() <= MAX_READ_BYTES }
            .sortedBy { it.path }
            .forEach { f ->
                if (hits.size >= MAX_HITS) return@forEach
                val text = runCatching { f.readText() }.getOrNull() ?: return@forEach
                if (text.contains('\u0000')) return@forEach
                text.lineSequence().forEachIndexed { i, line ->
                    if (hits.size < MAX_HITS && regex.containsMatchIn(line)) hits += "${rel(f)}:${i + 1}: ${line.take(300)}"
                }
            }
        if (hits.isEmpty()) return ToolResult("No matches.")
        return ToolResult(cap(hits.joinToString("\n")) + if (hits.size >= MAX_HITS) "\n[stopped at $MAX_HITS matches]" else "")
    }

    /** Runs a shell command in the project folder; [env] adds environment variables. */
    fun runShell(command: String, timeoutSeconds: Int, env: Map<String, String> = emptyMap()): ToolResult =
        runProcess(shell + command, timeoutSeconds, env)

    /** Runs any program with the same output capture, caps and [exit code: N] marker as the shell. */
    fun runProcess(cmd: List<String>, timeoutSeconds: Int, env: Map<String, String> = emptyMap(), replaceEnv: Boolean = false): ToolResult {
        val proc = ProcessBuilder(cmd).directory(root).redirectErrorStream(true)
            .apply { if (replaceEnv) environment().clear(); environment().putAll(env) }.start()
        val out = StringBuilder()
        val live = liveOutput.get()
        val reader = Thread {
            proc.inputStream.bufferedReader().use { r ->
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    synchronized(out) { if (out.length < MAX_SHELL_CAPTURE) out.append(buf, 0, n) }
                    live?.let { cb -> runCatching { cb(String(buf, 0, n)) } }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = proc.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        if (!finished) proc.destroyForcibly()
        reader.join(2_000)
        val text = synchronized(out) { out.toString() }
        val status = if (finished) "exit code: ${proc.exitValue()}" else "killed after ${timeoutSeconds}s timeout"
        return ToolResult("${capHeadTail(text).ifEmpty { "(no output)" }}\n[$status]", isError = !finished || proc.exitValue() != 0)
    }

    private class ToolError(message: String) : Exception(message)

    companion object {
        /** Set by the agent while a tool runs: receives command output as it arrives (for the UI). */
        val liveOutput = ThreadLocal<((String) -> Unit)?>()
        const val MAX_OUTPUT = 20_000
        const val MAX_READ_BYTES = 2_000_000L
        const val MAX_LIST = 500
        const val MAX_HITS = 200
        private const val MAX_SHELL_CAPTURE = 1_000_000
        private val SKIP_DIRS = setOf(".git", "node_modules", "build", ".gradle")

        fun defaultShell(): List<String> =
            if (File("/system/bin/sh").exists()) listOf("/system/bin/sh", "-c") else listOf("sh", "-c")

        internal fun cap(s: String) = if (s.length <= MAX_OUTPUT) s else s.take(MAX_OUTPUT) + "\n[output cut at $MAX_OUTPUT chars]"

        internal fun capHeadTail(s: String): String {
            if (s.length <= MAX_OUTPUT) return s
            val half = MAX_OUTPUT / 2
            return s.take(half) + "\n[... ${s.length - MAX_OUTPUT} chars omitted ...]\n" + s.takeLast(half)
        }

        /** Tool declarations. Kept as one literal so every request sends identical bytes. */
        val DEFINITIONS: JsonArray by lazy { AgentJson.parseToJsonElement(TOOLS_JSON).jsonArray }

        /** Tools that change nothing; never need approval. */
        val READ_ONLY = setOf("read_file", "list_dir", "search")
    }
}

private fun JsonObject.optStr(k: String) = this[k]?.jsonPrimitive?.contentOrNull
private fun JsonObject.str(k: String) = optStr(k) ?: throw IllegalArgumentException("missing argument '$k'")
private fun JsonObject.int(k: String) = this[k]?.jsonPrimitive?.intOrNull
private fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.booleanOrNull

private fun String.windowedCount(sub: String): Int {
    var count = 0
    var i = indexOf(sub)
    while (i >= 0) { count++; i = indexOf(sub, i + sub.length) }
    return count
}

private const val TOOLS_JSON = """
[
 {"type":"function","function":{"name":"read_file","description":"Read a text file in the workspace. Returns numbered lines.","parameters":{"type":"object","properties":{"path":{"type":"string","description":"Path relative to the workspace root"},"offset":{"type":"integer","description":"First line to read, 1-based (default 1)"},"limit":{"type":"integer","description":"Maximum lines to read (default 2000)"}},"required":["path"]}}},
 {"type":"function","function":{"name":"write_file","description":"Create or overwrite a file with the given content. Parent directories are created.","parameters":{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}}},
 {"type":"function","function":{"name":"edit_file","description":"Replace an exact string in a file. old_string must occur exactly once unless replace_all is true. Read the file first.","parameters":{"type":"object","properties":{"path":{"type":"string"},"old_string":{"type":"string"},"new_string":{"type":"string"},"replace_all":{"type":"boolean"}},"required":["path","old_string","new_string"]}}},
 {"type":"function","function":{"name":"list_dir","description":"List a directory in the workspace.","parameters":{"type":"object","properties":{"path":{"type":"string","description":"Directory, default the workspace root"}}}}},
 {"type":"function","function":{"name":"search","description":"Search file contents under a directory with a regular expression. Returns path:line: text.","parameters":{"type":"object","properties":{"pattern":{"type":"string"},"path":{"type":"string","description":"Directory, default the workspace root"}},"required":["pattern"]}}},
 {"type":"function","function":{"name":"run_shell","description":"Run a shell command in the workspace root and return its combined output and exit code.","parameters":{"type":"object","properties":{"command":{"type":"string"},"timeout_seconds":{"type":"integer","description":"Default 120, maximum 600"}},"required":["command"]}}}
]
"""
