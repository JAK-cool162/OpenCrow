package dev.opencrow.agent

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

class McpTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    @After fun stop() = server.stop(0)

    private val toolsJson = """{"tools":[{"name":"get weather","description":"Weather for a city","inputSchema":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}}]}"""

    /** A minimal MCP server over Streamable HTTP; answers with SSE when [sse] is true. */
    private fun httpServer(sse: Boolean): String {
        val seenSession = mutableListOf<String?>()
        server.createContext("/mcp") { ex ->
            val req = AgentJson.parseToJsonElement(ex.requestBody.readBytes().decodeToString()).let { it as kotlinx.serialization.json.JsonObject }
            seenSession += ex.requestHeaders.getFirst("Mcp-Session-Id")
            val id = req["id"]
            val method = req["method"].toString().trim('"')
            val result = when (method) {
                "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"weather"}}"""
                "tools/list" -> toolsJson
                "tools/call" -> """{"content":[{"type":"text","text":"Sunny in Bangkok"},{"type":"image","data":"AAAA","mimeType":"image/png"}]}"""
                else -> null
            }
            if (id == null || result == null) { ex.sendResponseHeaders(202, -1); ex.close(); return@createContext }
            if (method == "initialize") ex.responseHeaders.add("Mcp-Session-Id", "sess-7")
            val json = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
            val body = if (sse) "event: message\ndata: $json\n\n" else json
            ex.responseHeaders.add("Content-Type", if (sse) "text/event-stream" else "application/json")
            val b = body.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        server.start()
        return "http://127.0.0.1:${server.address.port}/mcp"
    }

    private fun check(url: String) {
        val s = McpServerTools("weather") { McpClient(HttpTransport(url)) }
        val tools = McpTools(listOf(s))
        val defs = tools.definitions()
        assertEquals("mcp__weather__get_weather", defs.single().toolName())
        val r = tools.run("mcp__weather__get_weather", """{"city":"Bangkok"}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text, r.text.contains("Sunny in Bangkok"))
        assertEquals("data:image/png;base64,AAAA", r.images!!.single())
    }

    @Test fun streamableHttpWithJsonReplies() = check(httpServer(sse = false))

    @Test fun streamableHttpWithSseReplies() = check(httpServer(sse = true))

    @Test fun stdioServerProcess() {
        // A tiny MCP server in sh: answers by method, using the ids the client sends (1, 2, 3).
        val script = File(tmp.root, "server.sh").apply {
            writeText("""
                while IFS= read -r line; do
                  case "${'$'}line" in
                    *'"initialize"'*) echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{},"serverInfo":{"name":"sh"}}}' ;;
                    *'"tools/list"'*) echo '{"jsonrpc":"2.0","method":"notifications/message","params":{}}'; echo '{"jsonrpc":"2.0","id":2,"result":$toolsJson}' ;;
                    *'"tools/call"'*) echo 'not json log line'; echo '{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"from stdio"}]}}' ;;
                  esac
                done
            """.trimIndent())
        }
        val s = McpServerTools("local") { McpClient(StdioTransport(ProcessBuilder("sh", script.path).start())) }
        val tools = McpTools(listOf(s))
        assertEquals(listOf("mcp__local__get_weather"), tools.definitions().map { it.toolName() })
        assertEquals("from stdio", tools.run("mcp__local__get_weather", "{}").text)
        s.close()
    }

    @Test fun unreachableServerIsReportedNotFatal() {
        val s = McpServerTools("down") { McpClient(HttpTransport("http://127.0.0.1:1/mcp")) }
        assertTrue(McpTools(listOf(s)).definitions().isEmpty())
        assertTrue(s.lastError != null)
    }
}
