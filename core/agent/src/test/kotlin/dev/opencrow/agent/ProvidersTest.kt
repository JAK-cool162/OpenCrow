package dev.opencrow.agent

import com.sun.net.httpserver.HttpServer
import dev.opencrow.cost.Usage
import kotlinx.serialization.json.JsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class ProvidersTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private var body = ""
    private val headers = mutableMapOf<String, String?>()
    @After fun stop() = server.stop(0)

    private fun serve(sse: String) {
        server.createContext("/v1/chat/completions") { ex ->
            body = ex.requestBody.readBytes().decodeToString()
            listOf("x-deepseek-harness-session-id", "HTTP-Referer").forEach { headers[it] = ex.requestHeaders.getFirst(it) }
            val b = sse.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        server.start()
    }

    @Test fun openAiDialectSendsAStandardRequestAndReadsCachedTokens() {
        serve(
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"hi\"}}]}\n\n" +
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":5,\"prompt_tokens_details\":{\"cached_tokens\":900}}}\n\n" +
                "data: [DONE]\n\n",
        )
        val client = DeepSeekClient({ "sk" }, "http://127.0.0.1:${server.address.port}/v1", effort = { "high" },
            dialect = Dialect.OPENAI, headers = mapOf("HTTP-Referer" to "https://opencrow.app"))
        val history = listOf(ChatMessage.user("q"), ChatMessage("assistant", "a", reasoningContent = "secret thoughts"), ChatMessage.user("again"))
        val r = client.complete("s1", "gpt-x", history, Workspace.DEFINITIONS, CancelToken()) {}
        assertEquals(Usage(900, 100, 5), r.usage)
        assertFalse("no DeepSeek thinking params", body.contains("thinking") || body.contains("reasoning_effort"))
        assertFalse("no reasoning_content for other providers", body.contains("reasoning_content"))
        assertEquals(null, headers["x-deepseek-harness-session-id"])
        assertEquals("https://opencrow.app", headers["HTTP-Referer"])
    }

    @Test fun deepSeekDialectIsUnchanged() {
        val msgs = listOf(ChatMessage("assistant", "a", reasoningContent = "r"))
        val ds = RequestBody.build("m", msgs, JsonArray(emptyList()), effort = "low")
        assertTrue(ds.contains("\"reasoning_content\":\"r\"") && ds.contains("\"reasoning_effort\":\"low\""))
    }

    @Test fun routingSendsProviderModelsToTheirClient() {
        val seen = mutableListOf<String>()
        fun fake(tag: String) = object : LlmClient {
            override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
                seen += "$tag:$model"; return LlmResponse(ChatMessage("assistant", "ok"), null, "stop")
            }
        }
        val r = RoutingLlmClient(fake("deepseek")) { id -> if (id == "openrouter") fake("openrouter") else null }
        r.complete("s", "deepseek-flash", emptyList(), JsonArray(emptyList()), CancelToken()) {}
        r.complete("s", "openrouter|anthropic/claude-sonnet-4", emptyList(), JsonArray(emptyList()), CancelToken()) {}
        assertEquals(listOf("deepseek:deepseek-flash", "openrouter:anthropic/claude-sonnet-4"), seen)
        val err = runCatching { r.complete("s", "nope|x", emptyList(), JsonArray(emptyList()), CancelToken()) {} }.exceptionOrNull()
        assertTrue(err!!.message!!.contains("Settings > Providers"))
    }
}
