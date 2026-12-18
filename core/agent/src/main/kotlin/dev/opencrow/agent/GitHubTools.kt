package dev.opencrow.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.zip.ZipInputStream

/**
 * GitHub tools, using the user's personal access token:
 * - github_api: any REST call (workflows, runs, logs, issues, ...)
 * - github_clone: download a repository (zipball) into the project
 * - github_push: commit project files to a branch through the Git Data API
 */
class GitHubTools(
    private val token: () -> String?,
    private val workspace: Workspace,
    private val apiBase: String = "https://api.github.com",
    /** GitHub rejected the token (401): the app marks the sign-in as expired. */
    private val onUnauthorized: () -> Unit = {},
) : ToolProvider {

    override fun definitions(): List<JsonObject> = DEFS
    override fun handles(name: String) = name in NAMES
    override fun isReadOnly(name: String, args: JsonObject) =
        name == "github_api" && (args["method"]?.jsonPrimitive?.contentOrNull ?: "GET").uppercase() == "GET"

    override fun run(name: String, argumentsJson: String): ToolResult {
        val t = token()?.takeIf { it.isNotBlank() } ?: return ToolResult("Error: GitHub isn't connected. Ask the user to add a token in Settings.", true)
        val args = runCatching { AgentJson.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { return ToolResult("Error: arguments are not valid JSON", true) }
        return try {
            when (name) {
                "github_api" -> api(t, args)
                "github_clone" -> clone(t, args)
                "github_push" -> push(t, args)
                else -> ToolResult("Error: unknown tool $name", true)
            }
        } catch (e: GitHubError) {
            ToolResult("Error: ${e.message}", true)
        } catch (e: Exception) {
            ToolResult("Error: ${e::class.simpleName}: ${e.message}", true)
        }
    }

    // ---------- github_api ----------

    private fun api(token: String, args: JsonObject): ToolResult {
        val method = (args.s("method") ?: "GET").uppercase()
        val path = args.s("path") ?: throw GitHubError("missing 'path'")
        if (!path.startsWith("/")) throw GitHubError("path must start with '/', e.g. /repos/owner/name")
        if (method !in setOf("GET", "POST", "PUT", "PATCH", "DELETE")) throw GitHubError("unsupported method $method")
        val body = args["body"]?.let { if (it is JsonObject || it is JsonArray) it.toString() else it.jsonPrimitive.contentOrNull }
        val (status, text) = request(token, method, path, body)
        val shown = Workspace.capHeadTail(text.ifBlank { "(empty body)" })
        return ToolResult("HTTP $status\n$shown", isError = status !in 200..299)
    }

    // ---------- github_clone ----------

    private fun clone(token: String, args: JsonObject): ToolResult {
        val repo = repoArg(args)
        val ref = args.s("ref")
        val dirName = args.s("dir") ?: repo.substringAfter('/')
        val target = workspace.resolve(dirName)
        val conn = open(token, "GET", "/repos/$repo/zipball" + (ref?.let { "/$it" } ?: ""))
        val status = conn.responseCode
        if (status !in 200..299) throw GitHubError("download failed: HTTP $status ${readError(conn).take(300)}")
        var files = 0
        target.mkdirs()
        val root = target.canonicalFile
        ZipInputStream(conn.inputStream.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                // Zipballs wrap everything in one "owner-repo-sha/" folder; drop it.
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty()) continue
                val out = File(root, rel).canonicalFile
                if (!out.path.startsWith(root.path + File.separator)) throw GitHubError("archive entry escapes the folder: ${e.name}")
                if (e.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                    files++
                }
            }
        }
        conn.disconnect()
        return ToolResult("Cloned $repo${ref?.let { "@$it" } ?: ""} into ${dirName.trimEnd('/')}/ ($files files)")
    }

    // ---------- github_push ----------

    private fun push(token: String, args: JsonObject): ToolResult {
        val repo = repoArg(args)
        val branch = args.s("branch") ?: throw GitHubError("missing 'branch'")
        val message = args.s("message") ?: throw GitHubError("missing 'message'")
        val base = workspace.resolve(args.s("dir") ?: ".")
        val paths = args["paths"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: throw GitHubError("missing 'paths'")
        val files = paths.flatMap { p ->
            val f = workspace.resolve(if (File(p).isAbsolute) p else File(base, p).path)
            if (f.isDirectory) f.walkTopDown().onEnter { it.name != ".git" }.filter { it.isFile }.toList() else listOf(f)
        }.distinct()
        if (files.isEmpty()) throw GitHubError("no files to push")
        files.forEach { if (!it.isFile) throw GitHubError("not a file: ${it.path}") }
        if (files.size > 300) throw GitHubError("too many files (${files.size}); push at most 300 at a time")

        // Current head of the branch, creating the branch from the default branch if needed.
        val (refStatus, refText) = request(token, "GET", "/repos/$repo/git/ref/heads/$branch", null)
        val parent: String = if (refStatus == 200) {
            obj(refText)["object"]!!.jsonObject.s("sha")!!
        } else {
            val defaultBranch = obj(ok(request(token, "GET", "/repos/$repo", null))).s("default_branch") ?: "main"
            val baseSha = obj(ok(request(token, "GET", "/repos/$repo/git/ref/heads/$defaultBranch", null)))["object"]!!.jsonObject.s("sha")!!
            ok(request(token, "POST", "/repos/$repo/git/refs", buildJsonObject { put("ref", "refs/heads/$branch"); put("sha", baseSha) }.toString()))
            baseSha
        }
        val baseTree = obj(ok(request(token, "GET", "/repos/$repo/git/commits/$parent", null)))["tree"]!!.jsonObject.s("sha")!!

        val entries = buildJsonArray {
            for (f in files) {
                val blob = obj(ok(request(token, "POST", "/repos/$repo/git/blobs", buildJsonObject {
                    put("content", Base64.getEncoder().encodeToString(f.readBytes()))
                    put("encoding", "base64")
                }.toString()))).s("sha")!!
                add(buildJsonObject {
                    put("path", f.canonicalFile.relativeTo(base.canonicalFile).invariantSeparatorsPath)
                    put("mode", if (f.canExecute()) "100755" else "100644")
                    put("type", "blob")
                    put("sha", blob)
                })
            }
        }
        val tree = obj(ok(request(token, "POST", "/repos/$repo/git/trees", buildJsonObject {
            put("base_tree", baseTree); put("tree", entries)
        }.toString()))).s("sha")!!
        val commit = obj(ok(request(token, "POST", "/repos/$repo/git/commits", buildJsonObject {
            put("message", message); put("tree", tree); put("parents", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(parent)) })
        }.toString()))).s("sha")!!
        ok(request(token, "PATCH", "/repos/$repo/git/refs/heads/$branch", buildJsonObject { put("sha", commit) }.toString()))
        return ToolResult("Pushed ${files.size} file(s) to $repo:$branch as commit ${commit.take(7)}")
    }

    // ---------- http ----------

    private fun open(token: String, method: String, path: String): HttpURLConnection =
        (URL(apiBase.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            setMethod(this, method)
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "OpenCrow")
        }

    private fun request(token: String, method: String, path: String, body: String?): Pair<Int, String> {
        val conn = open(token, method, path)
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val text = if (status in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else readError(conn)
            if (status == 401) {
                onUnauthorized()
                throw GitHubError("GitHub rejected OpenCrow's sign-in (expired or revoked). Ask the user to sign in to GitHub again in Settings > Misc > GitHub. Don't retry until then.")
            }
            return status to text
        } finally {
            conn.disconnect()
        }
    }

    private fun readError(conn: HttpURLConnection) = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()

    private fun ok(r: Pair<Int, String>): String {
        if (r.first !in 200..299) throw GitHubError("GitHub answered HTTP ${r.first}: ${r.second.take(300)}")
        return r.second
    }

    private fun obj(text: String): JsonObject = AgentJson.parseToJsonElement(text).jsonObject

    private fun repoArg(args: JsonObject): String {
        val repo = args.s("repo") ?: throw GitHubError("missing 'repo' (owner/name)")
        if (!Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo)) throw GitHubError("repo must look like owner/name")
        return repo
    }

    private class GitHubError(message: String) : Exception(message)

    companion object {
        val NAMES = setOf("github_api", "github_clone", "github_push")

        private val DEFS: List<JsonObject> by lazy {
            AgentJson.parseToJsonElement(
                """
                [
                 {"type":"function","function":{"name":"github_api","description":"Call the GitHub REST API with the user's token. Use for workflows (list, dispatch, runs, job logs), repos, issues and pull requests. GET runs without asking; other methods ask the user.","parameters":{"type":"object","properties":{"method":{"type":"string","description":"GET (default), POST, PUT, PATCH or DELETE"},"path":{"type":"string","description":"API path starting with /, e.g. /repos/owner/name/actions/runs?per_page=5"},"body":{"type":"object","description":"JSON body for POST/PUT/PATCH"}},"required":["path"]}}},
                 {"type":"function","function":{"name":"github_clone","description":"Download a GitHub repository into a folder of the project (no git history).","parameters":{"type":"object","properties":{"repo":{"type":"string","description":"owner/name"},"ref":{"type":"string","description":"Branch, tag or commit; default branch if omitted"},"dir":{"type":"string","description":"Project folder to extract into; defaults to the repo name"}},"required":["repo"]}}},
                 {"type":"function","function":{"name":"github_push","description":"Commit project files to a GitHub branch in one commit (creates the branch from the default branch if missing). Asks the user first.","parameters":{"type":"object","properties":{"repo":{"type":"string","description":"owner/name"},"branch":{"type":"string"},"message":{"type":"string","description":"Commit message"},"paths":{"type":"array","items":{"type":"string"},"description":"Files or folders to push, relative to dir"},"dir":{"type":"string","description":"Project folder that maps to the repository root (default: project root)"}},"required":["repo","branch","message","paths"]}}}
                ]
                """.trimIndent(),
            ).jsonArray.map { it.jsonObject }
        }
    }
}

/**
 * Android's HttpURLConnection accepts PATCH; the desktop JDK's refuses it, so tests
 * set the field directly (needs --add-opens java.base/java.net, set in the test task).
 */
internal fun setMethod(conn: HttpURLConnection, method: String) {
    try {
        conn.requestMethod = method
    } catch (e: java.net.ProtocolException) {
        val f = HttpURLConnection::class.java.getDeclaredField("method")
        f.isAccessible = true
        f.set(conn, method)
    }
}

private fun JsonObject.s(k: String): String? = (this[k] as? JsonElement)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
