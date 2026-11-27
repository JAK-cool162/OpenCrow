package dev.opencrow.agent

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** Runs the real HTTP client against a local fake DeepSeek endpoint. */
class DeepSeekClientTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private var seenBody = ""
    private val seenHeaders = mutableMapOf<String, String?>()

    @After fun stop() = server.stop(0)

    private fun serve(status: Int, body: String) {
        server.createContext("/chat/completions") { ex ->
            seenBody = ex.requestBody.readBytes().decodeToString()
            listOf("Authorization", "x-deepseek-harness-session-id").forEach { seenHeaders[it] = ex.requestHeaders.getFirst(it) }
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    private fun client() = DeepSeekClient(apiKey = { "sk-test" }, baseUrl = "http://127.0.0.1:${server.address.port}")

    @Test fun parsesStreamedTextToolCallsAndCacheUsage() {
        serve(200, listOf(
            """{"id":"resp-42","choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"plan"}}]}""",
            """{"choices":[{"index":0,"delta":{"content":"Let me "}}]}""",
            """{"choices":[{"index":0,"delta":{"content":"look."}}]}""",
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"read_file","arguments":"{\"pa"}}]}}]}""",
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"th\":\"a.txt\"}"}}]}}]}""",
            """{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":40,"prompt_cache_hit_tokens":1152,"prompt_cache_miss_tokens":48}}""",
        ).joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n")

        val deltas = mutableListOf<LlmDelta>()
        val r = client().complete("sess-1", "deepseek-chat", listOf(ChatMessage.user("hi")), Workspace.DEFINITIONS, CancelToken()) { deltas += it }

        assertEquals("Let me look.", r.message.content)
        assertEquals("plan", r.message.reasoningContent)
        assertEquals("read_file", r.message.toolCalls!!.single().function.name)
        assertEquals("""{"path":"a.txt"}""", r.message.toolCalls!!.single().function.arguments)
        assertEquals(1152L, r.usage!!.cacheHitTokens)
        assertEquals(48L, r.usage!!.cacheMissTokens)
        assertEquals("tool_calls", r.finishReason)
        assertEquals("resp-42", r.requestId)
        assertTrue(r.rawUsage!!.contains("\"prompt_cache_hit_tokens\":1152"))
        assertEquals(3, deltas.size)
        assertEquals("Bearer sk-test", seenHeaders["Authorization"])
        assertEquals("sess-1", seenHeaders["x-deepseek-harness-session-id"])
        assertTrue(seenBody.startsWith("""{"model":"deepseek-chat","messages":[{"role":"user","content":"hi"}],"tools":["""))
        assertTrue(seenBody.contains("\"include_usage\":true"))
    }

    @Test fun reportsHttpErrors() {
        serve(401, """{"error":{"message":"Authentication Fails"}}""")
        val e = runCatching {
            client().complete("s", "m", listOf(ChatMessage.user("hi")), Workspace.DEFINITIONS, CancelToken()) {}
        }.exceptionOrNull() as LlmException
        assertEquals(401, e.httpStatus)
        assertTrue(e.message, e.message!!.contains("Authentication Fails"))
    }

    @Test fun titleRequestIsSmallAndParsed() {
        serve(200, """{"id":"t-1","choices":[{"index":0,"message":{"role":"assistant","content":"\"Flappy Bird Game.\""}}],"usage":{"prompt_tokens":80,"completion_tokens":5,"prompt_cache_hit_tokens":0,"prompt_cache_miss_tokens":80}}""")
        val (title, r) = ChatTitles.generate("sk-test", "http://127.0.0.1:${server.address.port}", "deepseek-flash", "can you make a bird game?", "Sure, here it is")
        assertEquals("Flappy Bird Game", title)
        assertEquals("t-1", r.requestId)
        assertEquals(80L, r.usage!!.cacheMissTokens)
        assertTrue(!seenBody.contains("\"tools\""))
        assertTrue(seenBody.contains("\"thinking\":{\"type\":\"disabled\"}"))
    }

    @Test fun titleFallbackUsesFirstWords() {
        assertEquals("make me a game", ChatTitles.fallback("make   me a game"))
        assertTrue(ChatTitles.fallback("a".repeat(10) + " " + "b".repeat(50)).endsWith("…"))
    }
}
