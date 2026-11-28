package dev.opencrow.agent

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.opencrow.cost.CostLedger
import dev.opencrow.cost.PriceTable
import dev.opencrow.cost.Pricer
import dev.opencrow.cost.Usage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val calls = mutableListOf<String>()
    private val bodies = mutableListOf<String>()
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @After fun stop() = server.stop(0)

    private fun route(handler: (HttpExchange, String) -> Pair<Int, ByteArray>) {
        server.createContext("/") { ex ->
            val key = "${ex.requestMethod} ${ex.requestURI}"
            calls += key
            bodies += ex.requestBody.readBytes().decodeToString()
            val (status, body) = handler(ex, key)
            ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) } else ex.close()
        }
        server.start()
    }

    private fun json(s: String) = s.toByteArray()

    // ---------------- GitHub tools ----------------

    @Test fun apiGetIsReadOnlyAndSendsToken() {
        var auth: String? = null
        route { ex, _ -> auth = ex.requestHeaders.getFirst("Authorization"); 200 to json("""{"total_count":1}""") }
        val gh = GitHubTools({ "gho_test" }, Workspace(tmp.newFolder("p")), base)
        val r = gh.run("github_api", """{"path":"/repos/a/b/actions/runs"}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text.startsWith("HTTP 200"))
        assertEquals("Bearer gho_test", auth)
        assertTrue(gh.isReadOnly("github_api", kotlinx.serialization.json.buildJsonObject { }))
        assertFalse(gh.isReadOnly("github_push", kotlinx.serialization.json.buildJsonObject { }))
    }

    @Test fun notSignedInIsAClearError() {
        val gh = GitHubTools({ null }, Workspace(tmp.newFolder("p")), "http://unused")
        assertTrue(gh.run("github_api", """{"path":"/user"}""").text.contains("isn't connected"))
    }

    @Test fun cloneExtractsZipballAndBlocksEscapes() {
        fun zip(vararg entries: Pair<String, String>) = ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { z -> entries.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
        }.toByteArray()
        val good = zip("a-b-123/README.md" to "hi", "a-b-123/src/main.kt" to "fun main() {}")
        val evil = zip("a-b-123/../../escape.txt" to "x")
        route { _, key -> 200 to if (key.contains("evil")) evil else good }
        val ws = Workspace(tmp.newFolder("p"))
        val gh = GitHubTools({ "t" }, ws, base)
        val r = gh.run("github_clone", """{"repo":"a/b"}""")
        assertFalse(r.text, r.isError)
        assertEquals("fun main() {}", File(ws.root, "b/src/main.kt").readText())
        val bad = gh.run("github_clone", """{"repo":"a/evil"}""")
        assertTrue(bad.isError)
        assertFalse(File(tmp.root, "escape.txt").exists())
    }

    @Test fun pushMakesOneCommitThroughGitDataApi() {
        route { _, key ->
            when {
                key == "GET /repos/a/b/git/ref/heads/main" -> 200 to json("""{"object":{"sha":"parent1"}}""")
                key == "GET /repos/a/b/git/commits/parent1" -> 200 to json("""{"tree":{"sha":"tree0"}}""")
                key == "POST /repos/a/b/git/blobs" -> 201 to json("""{"sha":"blob${calls.size}"}""")
                key == "POST /repos/a/b/git/trees" -> 201 to json("""{"sha":"tree1"}""")
                key == "POST /repos/a/b/git/commits" -> 201 to json("""{"sha":"commit9abcdef"}""")
                key == "PATCH /repos/a/b/git/refs/heads/main" -> 200 to json("""{}""")
                else -> 404 to json("""{"message":"Not Found"}""")
            }
        }
        val ws = Workspace(tmp.newFolder("p"))
        File(ws.root, "site").mkdirs()
        File(ws.root, "site/index.html").writeText("<h1>hi</h1>")
        File(ws.root, "site/js/app.js").apply { parentFile.mkdirs(); writeText("1") }
        val r = GitHubTools({ "t" }, ws, base).run("github_push", """{"repo":"a/b","branch":"main","message":"Update site","paths":["."],"dir":"site"}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text.contains("2 file(s)"))
        assertTrue(r.text.contains("commit9"))
        assertEquals(listOf(
            "GET /repos/a/b/git/ref/heads/main", "GET /repos/a/b/git/commits/parent1",
            "POST /repos/a/b/git/blobs", "POST /repos/a/b/git/blobs",
            "POST /repos/a/b/git/trees", "POST /repos/a/b/git/commits", "PATCH /repos/a/b/git/refs/heads/main",
        ), calls)
        val tree = bodies[calls.indexOf("POST /repos/a/b/git/trees")]
        assertTrue(tree.contains("\"path\":\"index.html\"") && tree.contains("\"path\":\"js/app.js\""))
    }

    // ---------------- sign-in ----------------

    @Test fun deviceFlowGetsAToken() {
        var polls = 0
        route { _, key ->
            when (key) {
                "POST /login/device/code" -> 200 to json("""{"device_code":"dc","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","interval":5,"expires_in":900}""")
                "POST /login/oauth/access_token" -> 200 to json(if (++polls < 2) """{"error":"authorization_pending"}""" else """{"access_token":"gho_abc","token_type":"bearer"}""")
                "GET /user" -> 200 to json("""{"login":"octo"}""")
                else -> 404 to ByteArray(0)
            }
        }
        val auth = GitHubAuth("Iv1.client", webBase = base, apiBase = base)
        val code = auth.start()
        assertEquals("ABCD-1234", code.userCode)
        assertEquals(GitHubAuth.Poll.Pending, auth.poll(code))
        assertEquals(GitHubAuth.Poll.Token("gho_abc"), auth.poll(code))
        assertEquals("octo", auth.login("gho_abc"))
        assertTrue(bodies[0].contains("client_id=Iv1.client") && bodies[0].contains("scope=repo+workflow"))
    }

    // ---------------- plugins ----------------

    @Test fun pluginIsCreatedListedAndRunWithArguments() {
        val ws = Workspace(tmp.newFolder("p"))
        val plugins = PluginTools(tmp.newFolder("plugins"), ws)
        val created = plugins.run("create_plugin", """{"name":"greet","description":"Say hello","parameters":{"type":"object","properties":{"who":{"type":"string"}}},"script":"echo \"hello ${'$'}ARG_WHO\""}""")
        assertFalse(created.text, created.isError)
        assertEquals(listOf("create_plugin", "use_plugin", "plugins", "install_plugin", "greet"), plugins.definitions().map { it.toolName() })
        val out = plugins.run("greet", """{"who":"crow"}""")
        assertTrue(out.text, out.text.startsWith("hello crow"))
        assertTrue(plugins.run("use_plugin", """{"name":"greet","arguments":{"who":"again"}}""").text.startsWith("hello again"))
        plugins.setEnabled("greet", false)
        assertEquals(listOf("create_plugin", "use_plugin", "plugins", "install_plugin"), plugins.definitions().map { it.toolName() })
        assertTrue(plugins.run("create_plugin", """{"name":"read_file","description":"x","script":"x"}""").isError)
        assertTrue(plugins.run("create_plugin", """{"name":"greet","description":"x","script":"x"}""").text.contains("overwrite"))
    }

    @Test fun linuxPluginsRunTheirCommandWithFilesSetupAndImages() {
        val root = tmp.newFolder("proj")
        val ws = Workspace(root)
        val pluginDir = tmp.newFolder("plugins2")
        val ran = mutableListOf<String>()
        // Stand-in for Linux: maps /opt/opencrow-plugins to the plugins folder and runs sh in the project.
        val linux = { command: String, env: Map<String, String>, timeout: Int ->
            ran += command
            val real = command.replace("/opt/opencrow-plugins", pluginDir.path)
            ws.runShell(real, timeout, env.mapValues { (_, v) -> v.replace("/opt/opencrow-plugins", pluginDir.path) })
        }
        val plugins = PluginTools(pluginDir, ws, linux)
        java.io.File(root, "pic.png").writeBytes(byteArrayOf(1, 2, 3))
        val created = plugins.run("create_plugin", """{"name":"shout","description":"Upper-case text","runtime":"linux","command":"sh main.sh","setup":"echo setup > setup.log","files":{"main.sh":"echo \"${'$'}ARG_TEXT\" | tr a-z A-Z\necho @image pic.png"},"parameters":{"type":"object","properties":{"text":{"type":"string"}}}}""")
        assertFalse(created.text, created.isError)
        val r = plugins.run("use_plugin", """{"name":"shout","arguments":{"text":"caw"}}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text, r.text.startsWith("CAW"))
        assertFalse(r.text.contains("@image"))
        assertEquals(1, r.images?.size)
        assertTrue(ran[1], ran[1].contains("/opt/opencrow-plugins/shout/main.sh"))
        plugins.run("shout", """{"text":"x"}""")
        assertEquals("setup runs once", 3, ran.size)
        assertTrue(plugins.run("plugins", "{}").text.contains("shout [linux]"))
        assertTrue(plugins.run("plugins", """{"name":"shout"}""").text.contains("main.sh"))
        assertTrue(plugins.run("create_plugin", """{"name":"bad","description":"x","files":{"../escape.sh":"x"},"command":"sh x"}""").isError)
    }

    // ---------------- frozen tool list per chat ----------------

    private class Recorder : LlmClient {
        val toolNames = mutableListOf<List<String?>>()
        override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
            toolNames += tools.map { it.jsonObject.toolName() }
            return LlmResponse(ChatMessage("assistant", "ok"), Usage(0, 10, 1), "stop")
        }
    }

    private fun agent(store: ConversationStore, llm: LlmClient, ws: Workspace, extra: List<ToolProvider>) =
        CostLedger(Pricer { _, _ -> PriceTable(0.1, 1.0, 2.0) }).let { ledger ->
            Agent(store, llm, ws, ledger, null, { true }, { "m" }, "sys", extraTools = extra)
        }

    @Test fun toolListIsFrozenWhenTheChatStarts() {
        val ws = Workspace(tmp.newFolder("p"))
        val plugins = PluginTools(tmp.newFolder("plugins"), ws)
        val store = ConversationStore(tmp.newFolder("chat"))
        val llm = Recorder()
        runBlocking { agent(store, llm, ws, listOf(plugins)).send("hi") {} }
        plugins.run("create_plugin", """{"name":"later","description":"d","script":"true"}""")
        runBlocking { agent(store, llm, ws, listOf(plugins)).send("again") {} }
        assertEquals(llm.toolNames[0], llm.toolNames[1]) // same chat: unchanged, cache stays warm
        assertFalse("later" in llm.toolNames[1])

        val fresh = ConversationStore(tmp.newFolder("chat2"))
        runBlocking { agent(fresh, llm, ws, listOf(plugins)).send("new chat") {} }
        assertTrue("later" in llm.toolNames[2]) // new chat sees the plugin
    }

    @Test fun chatsFromBeforeFrozenToolsKeepTheOriginalSix() {
        val ws = Workspace(tmp.newFolder("p"))
        val store = ConversationStore(tmp.newFolder("chat"))
        store.append(ChatMessage.system("sys")); store.append(ChatMessage.user("old")); store.append(ChatMessage("assistant", "old answer"))
        val llm = Recorder()
        runBlocking { agent(store, llm, ws, listOf(PluginTools(tmp.newFolder("plugins"), ws))).send("hi") {} }
        assertEquals(Workspace.DEFINITIONS.map { it.jsonObject.toolName() }, llm.toolNames.single())
    }

    // ---------------- web and vision ----------------

    private val png1x1 = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")

    private fun webRoutes() = route { ex, key ->
        when {
            key.startsWith("GET /page") -> { ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8"); 200 to json("<html><head><script>var x=1</script><style>p{}</style></head><body><h1>Crows</h1><p>Clever &amp; social birds.</p></body></html>") }
            key.startsWith("GET /bird.png") -> { ex.responseHeaders.add("Content-Type", "image/png"); 200 to png1x1 }
            key.startsWith("GET /old") -> { ex.responseHeaders.add("Location", "/page"); 301 to ByteArray(0) }
            else -> 404 to json("nope")
        }
    }

    @Test fun fetchReturnsReadableTextAndFollowsRedirects() {
        webRoutes()
        val web = WebTools(Workspace(tmp.newFolder("p")))
        val r = web.run("fetch", """{"url":"$base/old"}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text, r.text.contains("Crows\nClever & social birds."))
        assertFalse(r.text.contains("var x"))
        assertTrue(web.isReadOnly("fetch", kotlinx.serialization.json.buildJsonObject { }))
    }

    @Test fun fetchSavesBinaryAndViewImageAttachesIt() {
        webRoutes()
        val ws = Workspace(tmp.newFolder("p"))
        val web = WebTools(ws)
        assertTrue(web.run("fetch", """{"url":"$base/bird.png"}""").text.contains("not text"))
        val saved = web.run("fetch", """{"url":"$base/bird.png","save_to":"img/bird.png"}""")
        assertFalse(saved.text, saved.isError)
        assertTrue(File(ws.root, "img/bird.png").length() > 0)
        val seen = web.run("view_image", """{"path":"img/bird.png"}""")
        assertFalse(seen.text, seen.isError)
        assertTrue(seen.images!!.single().startsWith("data:image/png;base64,iVBOR"))
        assertTrue(WebTools(ws, visionAvailable = { false }).run("view_image", """{"path":"img/bird.png"}""").text.contains("can't see images"))
        File(ws.root, "notes.txt").writeText("hi")
        assertTrue(web.run("view_image", """{"path":"notes.txt"}""").isError)
    }

    @Test fun imagesGoOnTheWireAsContentPartsAndStayByteStable() {
        val msg = ChatMessage.tool("c1", "Image attached.").copy(images = listOf("data:image/png;base64,AAAA"))
        assertEquals(
            """{"role":"tool","content":[{"type":"text","text":"Image attached."},{"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}],"tool_call_id":"c1"}""",
            RequestBody.wireMessage(msg),
        )
        // Plain messages serialize exactly as before images existed.
        assertEquals("""{"role":"user","content":"hi"}""", RequestBody.wireMessage(ChatMessage.user("hi")))
        // Stored and reloaded, the image message produces the same bytes.
        val store = ConversationStore(tmp.newFolder("chat"))
        store.append(msg)
        assertEquals(RequestBody.wireMessage(msg), RequestBody.wireMessage(ConversationStore(File(tmp.root, "chat")).messages().single()))
    }

    @Test fun pluginDownloadStepRunsBeforeTheScript() {
        webRoutes()
        val ws = Workspace(tmp.newFolder("p"))
        val plugins = PluginTools(tmp.newFolder("plugins"), ws)
        val made = plugins.run("create_plugin", """{"name":"grab","description":"d","parameters":{"type":"object","properties":{"file":{"type":"string"}}},"download":{"url":"$base/{file}","to":"dl/{file}"},"script":"ls -l \"${'$'}DOWNLOADED\" | wc -l"}""")
        assertFalse(made.text, made.isError)
        val out = plugins.run("grab", """{"file":"bird.png"}""")
        assertTrue(out.text, out.text.startsWith("1"))
        assertTrue(File(ws.root, "dl/bird.png").exists())
    }

    // ---------------- subagents ----------------

    /** Answers by role: the subagent's first request gets a tool call, everything else plain text. */
    private class Scripted(val steps: MutableList<ChatMessage>) : LlmClient {
        val sessions = mutableListOf<String>()
        override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
            sessions += sessionId
            return LlmResponse(steps.removeAt(0), Usage(0, 10, 1), "stop")
        }
    }

    @Test fun subagentRunsItsOwnConversationAndReportsBack() {
        val ws = Workspace(tmp.newFolder("p"))
        val ledger = CostLedger(Pricer { _, _ -> PriceTable(0.1, 1.0, 2.0) })
        val llm = Scripted(mutableListOf(
            // parent: delegate
            ChatMessage("assistant", "", toolCalls = listOf(ToolCall("c1", function = FunctionCall("subagent", """{"description":"count files","prompt":"Write a.txt then report"}""")))),
            // subagent: write a file, then answer
            ChatMessage("assistant", "", toolCalls = listOf(ToolCall("s1", function = FunctionCall("write_file", """{"path":"a.txt","content":"x"}""")))),
            ChatMessage("assistant", "Wrote a.txt."),
            // parent: final answer
            ChatMessage("assistant", "The helper wrote a.txt."),
        ))
        val events = mutableListOf<String>()
        val subDir = tmp.newFolder("subs")
        lateinit var subs: SubagentTools
        subs = SubagentTools(subDir, { store ->
            Agent(store, llm, ws, ledger, null, { true }, { "m" }, SubagentTools.systemPrompt("demo"))
        }) { d, e -> if (e is AgentEvent.ToolStarted) events += "$d:${e.name}" }
        val parentStore = ConversationStore(tmp.newFolder("chat"))
        val parent = Agent(parentStore, llm, ws, ledger, null, { true }, { "m" }, "sys", extraTools = listOf(subs))
        runBlocking { parent.send("do it") {} }

        assertEquals("x", File(ws.root, "a.txt").readText())
        val toolResult = parentStore.messages().first { it.role == "tool" }
        assertEquals("Wrote a.txt.", toolResult.content)
        assertEquals("The helper wrote a.txt.", parentStore.messages().last().content)
        assertEquals(listOf("count files:write_file"), events)
        // The subagent has its own session and doesn't offer the subagent tool itself.
        assertEquals(2, llm.sessions.toSet().size)
        assertFalse(File(subDir, "sub-1/tools.json").readText().contains("\"subagent\""))
    }
}
