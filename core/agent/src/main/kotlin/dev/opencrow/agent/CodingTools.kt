package dev.opencrow.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File

/**
 * The coding tools new chats get, matching DeepSeek Harness's tool set (names, parameters
 * and result formats): read, write, edit, apply_patch, glob, grep, bash. DeepSeek's models
 * are built alongside that harness, and these tools let one call do what used to take
 * several: apply_patch changes several files and places at once, grep and glob replace
 * exploratory shell commands.
 */
class CodingTools(private val workspace: Workspace) : ToolProvider {

    override fun definitions(): List<JsonObject> = DEFS
    override fun handles(name: String) = name in NAMES
    override fun isReadOnly(name: String, args: JsonObject) = name in READ_ONLY

    override fun run(name: String, argumentsJson: String): ToolResult {
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON: ${it.message}", true) }
        return try {
            when (name) {
                "read" -> read(args)
                "write" -> write(args)
                "edit" -> edit(args)
                "apply_patch" -> ApplyPatch(workspace).apply(args.s("input") ?: fail("missing 'input'"))
                "glob" -> glob(args)
                "grep" -> grep(args)
                "bash" -> bash(args)
                else -> ToolResult("Error: unknown tool $name", true)
            }
        } catch (e: ToolFailure) {
            ToolResult("Error: ${e.message}", true)
        } catch (e: Exception) {
            ToolResult("Error: ${e::class.simpleName}: ${e.message}", true)
        }
    }

    private fun read(a: JsonObject): ToolResult {
        val path = a.s("file_path") ?: fail("missing 'file_path'")
        val f = workspace.resolve(path)
        if (!f.isFile) fail("not a file: $path")
        if (f.length() > Workspace.MAX_READ_BYTES) fail("file is ${f.length()} bytes; use grep, or read a range with offset and limit")
        val lines = f.readLines()
        val offset = (a.n("offset") ?: 1).coerceAtLeast(1)
        val limit = (a.n("limit") ?: 2000).coerceIn(1, 5000)
        val out = StringBuilder()
        var shown = 0
        for (i in (offset - 1) until minOf(lines.size, offset - 1 + limit)) {
            val line = lines[i].let { if (it.length > 2000) it.take(2000) + "... (line truncated to 2000 chars)" else it }
            if (out.length + line.length > READ_MAX_CHARS) break
            out.append(i + 1).append('\t').append(line).append('\n')
            shown++
        }
        if (lines.isEmpty()) return ToolResult("(empty file)")
        val end = offset - 1 + shown
        if (end < lines.size) out.append("[showing lines $offset-$end of ${lines.size}; continue with offset=${end + 1}]")
        return ToolResult(out.toString().trimEnd('\n'))
    }

    private fun write(a: JsonObject): ToolResult {
        val path = a.s("file_path") ?: fail("missing 'file_path'")
        val content = a.s("content") ?: fail("missing 'content'")
        val f = workspace.resolve(path)
        val existed = f.exists()
        f.parentFile?.mkdirs()
        f.writeText(content)
        return ToolResult("${if (existed) "Replaced" else "Created"} $path (${content.lines().size} lines)")
    }

    private fun edit(a: JsonObject): ToolResult {
        val path = a.s("file_path") ?: fail("missing 'file_path'")
        val old = a.s("old_string") ?: fail("missing 'old_string'")
        val new = a.s("new_string") ?: fail("missing 'new_string'")
        val all = a["replace_all"]?.jsonPrimitive?.booleanOrNull == true
        val f = workspace.resolve(path)
        if (!f.isFile) fail("not a file: $path")
        if (old.isEmpty()) fail("old_string is empty")
        val text = f.readText()
        val count = text.occurrences(old)
        if (count == 0) fail("old_string not found in $path; read the file and copy the text exactly")
        if (count > 1 && !all) fail("old_string matches $count places in $path; add surrounding lines to make it unique, or set replace_all")
        f.writeText(if (all) text.replace(old, new) else text.replaceFirst(old, new))
        return ToolResult("Edited $path (${if (all) "$count replacements" else "1 replacement"})")
    }

    private fun glob(a: JsonObject): ToolResult {
        val pattern = a.s("pattern") ?: fail("missing 'pattern'")
        val base = workspace.resolve(a.s("path") ?: ".")
        if (!base.isDirectory) fail("not a directory: ${a.s("path")}")
        val rx = globRegex(pattern)
        val anchored = pattern.contains('/')
        val hits = base.walkTopDown().onEnter { it == base || it.name !in SKIP_DIRS }.filter { it.isFile }.filter { f ->
            val rel = f.relativeTo(base).invariantSeparatorsPath
            rx.matches(if (anchored) rel else f.name)
        }.sortedByDescending { it.lastModified() }.toList()
        if (hits.isEmpty()) return ToolResult("No files match $pattern")
        val shown = hits.take(100).joinToString("\n") { workspace.display(it) }
        return ToolResult(shown + if (hits.size > 100) "\n[${hits.size - 100} more; narrow the pattern]" else "")
    }

    private fun grep(a: JsonObject): ToolResult {
        val pattern = a.s("pattern") ?: fail("missing 'pattern'")
        val rx = try { Regex(pattern) } catch (e: Exception) { fail("invalid regex: ${e.message}") }
        val start = workspace.resolve(a.s("path") ?: ".")
        val include = a.s("include")?.let { globRegex(it) }
        val files = if (start.isFile) sequenceOf(start) else start.walkTopDown().onEnter { it == start || it.name !in SKIP_DIRS }.filter { it.isFile }
        val out = StringBuilder()
        var matches = 0
        for (f in files.sortedBy { it.path }) {
            if (matches >= MAX_MATCHES) break
            if (include != null && !include.matches(f.name)) continue
            if (f.length() > Workspace.MAX_READ_BYTES) continue
            val text = runCatching { f.readText() }.getOrNull() ?: continue
            if (text.contains('\u0000')) continue
            var header = false
            text.lineSequence().forEachIndexed { i, line ->
                if (matches < MAX_MATCHES && rx.containsMatchIn(line)) {
                    if (!header) { out.append(workspace.display(f)).append(":\n"); header = true }
                    out.append("  ").append(i + 1).append(": ").append(line.take(300)).append('\n')
                    matches++
                }
            }
        }
        if (matches == 0) return ToolResult("No matches for $pattern")
        return ToolResult(Workspace.cap(out.toString().trimEnd()) + if (matches >= MAX_MATCHES) "\n[stopped at $MAX_MATCHES matches; narrow the search]" else "")
    }

    private fun bash(a: JsonObject): ToolResult {
        val command = a.s("command") ?: fail("missing 'command'")
        val timeoutMs = (a["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 120_000L).coerceIn(1_000L, 600_000L)
        val workdir = a.s("workdir")?.let { workspace.resolve(it) }
        val cmd = if (workdir != null && workdir != workspace.root) "cd \"${workdir.path}\" && $command" else command
        return workspace.runShell(cmd, (timeoutMs / 1000).toInt().coerceAtLeast(1))
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.n(k: String) = this[k]?.jsonPrimitive?.intOrNull ?: this[k]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toInt()

    companion object {
        val NAMES = setOf("read", "write", "edit", "apply_patch", "glob", "grep", "bash")
        val READ_ONLY = setOf("read", "glob", "grep")
        private const val READ_MAX_CHARS = 50_000
        private const val MAX_MATCHES = 250
        private val SKIP_DIRS = setOf(".git", "node_modules", "build", ".gradle")

        /** Glob to regex: `**` any depth, `*` within a segment, `?` one char, `{a,b}` alternatives. */
        fun globRegex(glob: String): Regex {
            val sb = StringBuilder()
            var i = 0
            while (i < glob.length) {
                val c = glob[i]
                when {
                    glob.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 3; continue }
                    glob.startsWith("**", i) -> { sb.append(".*"); i += 2; continue }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    c == '{' -> sb.append("(?:")
                    c == '}' -> sb.append(")")
                    c == ',' -> sb.append("|")
                    else -> sb.append(Regex.escape(c.toString()))
                }
                i++
            }
            return Regex(sb.toString())
        }

        private val DEFS: List<JsonObject> by lazy {
            AgentJson.parseToJsonElement(
                """
                [
                 {"type":"function","function":{"name":"read","description":"Read a UTF-8 text file and return line-numbered content.","parameters":{"type":"object","properties":{"file_path":{"type":"string","description":"Path to read, relative to the project."},"offset":{"type":"number","description":"1-based first line to return. Defaults to 1."},"limit":{"type":"number","description":"Maximum number of lines to return. Defaults to 2000."}},"required":["file_path"]}}},
                 {"type":"function","function":{"name":"write","description":"Create or fully replace a UTF-8 text file.","parameters":{"type":"object","properties":{"file_path":{"type":"string","description":"Path to write. Provide file_path before content in the arguments."},"content":{"type":"string","description":"Full UTF-8 text content to write."}},"required":["file_path","content"]}}},
                 {"type":"function","function":{"name":"edit","description":"Edit an existing UTF-8 text file by replacing literal text.","parameters":{"type":"object","properties":{"file_path":{"type":"string","description":"Path to edit. Provide file_path before old_string and new_string in the arguments."},"old_string":{"type":"string","description":"Literal text to replace."},"new_string":{"type":"string","description":"Literal replacement text. Use an empty string to delete the match."},"replace_all":{"type":"boolean","description":"Replace all matches. Defaults to false; when false, old_string must appear exactly once."}},"required":["file_path","old_string","new_string"]}}},
                 {"type":"function","function":{"name":"apply_patch","description":"Create, update, delete, or move UTF-8 text files with one patch; prefer it over multiple edit calls when a change spans several files or separated regions.","parameters":{"type":"object","properties":{"input":{"type":"string","description":"Patch text: start with *** Begin Patch and end with *** End Patch. Use *** Add File: path with + lines; *** Update File: path, optionally followed by *** Move to: path, with @@ or @@ context and space-prefixed context, + added, or - removed lines; *** End of File anchors the last hunk to the file end. Use *** Delete File: path to delete. Paths are relative to the project."}},"required":["input"]}}},
                 {"type":"function","function":{"name":"glob","description":"Find files, not directories, whose paths match a glob pattern. Returns up to 100 paths, newest first.","parameters":{"type":"object","properties":{"pattern":{"type":"string","description":"Glob pattern (e.g. \"**/*.kt\", \"src/**/*.test.js\"). A pattern with no \"/\" matches the file name at any depth."},"path":{"type":"string","description":"Directory to search in. Defaults to the project."}},"required":["pattern"]}}},
                 {"type":"function","function":{"name":"grep","description":"Search file contents with a regular expression. Returns matching lines with line numbers, grouped by file. Returns up to 250 matches.","parameters":{"type":"object","properties":{"pattern":{"type":"string","description":"Regular expression to search for."},"path":{"type":"string","description":"File or directory to search. Defaults to the project."},"include":{"type":"string","description":"One glob filter for which files to search (e.g. \"*.kt\", \"*.{js,jsx}\")."}},"required":["pattern"]}}},
                 {"type":"function","function":{"name":"bash","description":"Run a command in the phone's shell (Android toybox sh: no curl, wget, python, node or git) and return its output. Each call runs in a fresh shell; pass workdir instead of using cd. Long output keeps its start and end.","parameters":{"type":"object","properties":{"description":{"type":"string","description":"What the command does, 5-10 words (shown to the user)."},"command":{"type":"string","description":"The command to run."},"timeoutMs":{"type":"number","description":"Timeout in milliseconds (default 120000, max 600000)."},"workdir":{"type":"string","description":"Working directory; defaults to the project."}},"required":["description","command"]}}}
                ]
                """.trimIndent(),
            ).jsonArray.map { it.jsonObject }
        }
    }
}

internal class ToolFailure(message: String) : Exception(message)
internal fun fail(message: String): Nothing = throw ToolFailure(message)

internal fun String.occurrences(sub: String): Int {
    var count = 0
    var i = indexOf(sub)
    while (i >= 0) { count++; i = indexOf(sub, i + sub.length) }
    return count
}

/**
 * DeepSeek Harness's patch format. The whole patch is parsed and matched against the
 * current files before anything is written, so a rejected patch changes nothing.
 */
class ApplyPatch(private val workspace: Workspace) {
    private sealed interface Op { val path: String }
    private data class Add(override val path: String, val content: String) : Op
    private data class Delete(override val path: String) : Op
    private data class Update(override val path: String, val moveTo: String?, val hunks: List<Hunk>) : Op
    private data class Hunk(val header: String?, val lines: List<String>, val atEof: Boolean)

    fun apply(input: String): ToolResult {
        val ops = parse(input)
        if (ops.isEmpty()) fail("the patch has no file operations")
        // Plan every change in memory first.
        val writes = LinkedHashMap<File, String>()
        val deletes = mutableListOf<File>()
        val summary = mutableListOf<String>()
        for (op in ops) {
            val f = workspace.resolve(op.path)
            when (op) {
                is Add -> {
                    if (f.exists()) fail("*** Add File: ${op.path} already exists; use *** Update File")
                    writes[f] = op.content
                    summary += "Added ${op.path} (${op.content.lines().size} lines)"
                }
                is Delete -> {
                    if (!f.isFile) fail("*** Delete File: ${op.path} doesn't exist")
                    deletes += f
                    summary += "Deleted ${op.path}"
                }
                is Update -> {
                    val current = writes[f] ?: run { if (!f.isFile) fail("*** Update File: ${op.path} doesn't exist"); f.readText() }
                    val (updated, added, removed) = applyHunks(op.path, current, op.hunks)
                    if (op.moveTo != null) {
                        val target = workspace.resolve(op.moveTo)
                        if (target.exists() && target != f) fail("*** Move to: ${op.moveTo} already exists")
                        writes.remove(f); deletes += f; writes[target] = updated
                        summary += "Updated ${op.path} -> ${op.moveTo} (+$added -$removed)"
                    } else {
                        writes[f] = updated
                        summary += "Updated ${op.path} (+$added -$removed)"
                    }
                }
            }
        }
        // Then apply, in order.
        for (f in deletes) if (f !in writes) f.delete()
        for ((f, text) in writes) { f.parentFile?.mkdirs(); f.writeText(text) }
        return ToolResult(summary.joinToString("\n"))
    }

    private fun parse(input: String): List<Op> {
        val lines = input.replace("\r\n", "\n").lines().dropLastWhile { it.isBlank() }
        var i = lines.indexOfFirst { it.trim() == "*** Begin Patch" }
        if (i < 0) fail("the patch must start with *** Begin Patch")
        i++
        val ops = mutableListOf<Op>()
        fun isHeader(l: String) = l.startsWith("*** ")
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.trim() == "*** End Patch" -> return ops
                line.startsWith("*** Add File: ") -> {
                    val path = line.removePrefix("*** Add File: ").trim(); i++
                    val body = mutableListOf<String>()
                    while (i < lines.size && !isHeader(lines[i])) {
                        val l = lines[i]
                        if (!l.startsWith("+")) fail("in *** Add File: $path every line must start with +")
                        body += l.substring(1); i++
                    }
                    ops += Add(path, body.joinToString("\n") + "\n")
                }
                line.startsWith("*** Delete File: ") -> { ops += Delete(line.removePrefix("*** Delete File: ").trim()); i++ }
                line.startsWith("*** Update File: ") -> {
                    val path = line.removePrefix("*** Update File: ").trim(); i++
                    var moveTo: String? = null
                    if (i < lines.size && lines[i].startsWith("*** Move to: ")) { moveTo = lines[i].removePrefix("*** Move to: ").trim(); i++ }
                    val hunks = mutableListOf<Hunk>()
                    var header: String? = null
                    var body = mutableListOf<String>()
                    fun flush(eof: Boolean = false) {
                        if (body.isNotEmpty() || eof) hunks += Hunk(header, body, eof)
                        body = mutableListOf(); header = null
                    }
                    while (i < lines.size && (!isHeader(lines[i]) || lines[i] == "*** End of File")) {
                        val l = lines[i]
                        when {
                            l == "*** End of File" -> flush(eof = true)
                            l.startsWith("@@") -> { flush(); header = l.removePrefix("@@").trim().ifEmpty { null } }
                            l.isEmpty() -> body += " "
                            l[0] == ' ' || l[0] == '+' || l[0] == '-' -> body += l
                            else -> fail("in *** Update File: $path, line \"${l.take(60)}\" must start with space, + or -")
                        }
                        i++
                    }
                    flush()
                    if (hunks.isEmpty() && moveTo == null) fail("*** Update File: $path has no changes")
                    ops += Update(path, moveTo, hunks)
                }
                line.isBlank() -> i++
                else -> fail("unexpected line in patch: \"${line.take(60)}\"")
            }
        }
        fail("the patch must end with *** End Patch")
    }

    private fun applyHunks(path: String, text: String, hunks: List<Hunk>): Triple<String, Int, Int> {
        val endsWithNewline = text.endsWith("\n")
        val lines = text.removeSuffix("\n").split('\n').toMutableList().let { if (text.isEmpty()) mutableListOf() else it }
        var cursor = 0
        var added = 0
        var removed = 0
        for (h in hunks) {
            val old = h.lines.filter { it[0] != '+' }.map { it.substring(1) }
            added += h.lines.count { it[0] == '+' }
            removed += h.lines.count { it[0] == '-' }
            var from = cursor
            if (h.header != null) {
                val at = (cursor until lines.size).firstOrNull { lines[it].contains(h.header) }
                    ?: fail("in $path, couldn't find the line \"${h.header.take(60)}\" given after @@")
                from = at + if (old.isEmpty() || lines[at].trim() != old.first().trim()) 1 else 0
            }
            val pos = when {
                old.isEmpty() -> if (h.atEof || h.header == null) lines.size else from
                h.atEof -> (lines.size - old.size).takeIf { it >= from && matchAt(lines, it, old) != null }
                else -> findFrom(lines, from, old)
            } ?: fail("in $path, these lines weren't found (read the file and include exact context):\n" + old.take(6).joinToString("\n"))
            // Context lines keep the file's own text: a loose match (spacing) must not rewrite them.
            val original = lines.subList(pos, pos + old.size).toList()
            var oi = 0
            val replacement = h.lines.mapNotNull { l ->
                when (l[0]) {
                    ' ' -> original[oi++]
                    '-' -> { oi++; null }
                    else -> l.substring(1)
                }
            }
            repeat(old.size) { lines.removeAt(pos) }
            lines.addAll(pos, replacement)
            cursor = pos + replacement.size
        }
        val out = lines.joinToString("\n")
        return Triple(if (endsWithNewline || text.isEmpty()) "$out\n" else out, added, removed)
    }

    /** Exact match first, then ignoring trailing spaces, then ignoring indentation. */
    private fun findFrom(lines: List<String>, from: Int, old: List<String>): Int? {
        for (norm in listOf<(String) -> String>({ it }, { it.trimEnd() }, { it.trim() })) {
            for (i in from..(lines.size - old.size)) {
                if (old.indices.all { norm(lines[i + it]) == norm(old[it]) }) return i
            }
        }
        return null
    }

    private fun matchAt(lines: List<String>, at: Int, old: List<String>): Int? =
        if (old.indices.all { lines[at + it].trimEnd() == old[it].trimEnd() }) at else null
}
