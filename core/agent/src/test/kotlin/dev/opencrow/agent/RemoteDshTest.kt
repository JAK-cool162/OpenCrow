package dev.opencrow.agent

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

class RemoteDshTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val seen = mutableListOf<String>()
    private val url get() = "http://127.0.0.1:${server.address.port}"

    @After fun stop() = server.stop(0)

    private fun serve(vararg routes: Pair<String, (String) -> String>) {
        routes.forEach { (path, fn) ->
            server.createContext(path) { ex ->
                val body = ex.requestBody.readBytes().decodeToString()
                seen += "${ex.requestMethod} ${ex.requestURI} auth=${ex.requestHeaders.getFirst("Authorization")} $body"
                if (ex.requestHeaders.getFirst("Authorization") != "Bearer tok") {
                    ex.sendResponseHeaders(401, -1); ex.close(); return@createContext
                }
                val out = fn(body).toByteArray()
                ex.sendResponseHeaders(200, out.size.toLong()); ex.responseBody.use { it.write(out) }
            }
        }
        server.start()
    }

    @Test fun listsChatsAndSendsMessagesWithTheToken() {
        serve(
            "/v1/info" to { """{"cwd":"/work/app","model":"deepseek-v4-flash","effort":"high","host":"pc"}""" },
            "/v1/sessions" to { """{"sessions":[{"id":"a","title":"Fix bug","updated":5,"messages":2,"running":true}]}""" },
            "/v1/sessions/a/prompt" to { """{"messageId":"m"}""" },
        )
        val c = RemoteDshClient(url, "tok")
        assertEquals("/work/app", c.info().cwd)
        assertEquals(RemoteChat("a", "Fix bug", 5, 2, true), c.chats().single())
        c.prompt("a", "hi", listOf("QUJD" to "image/png"))
        assertTrue(seen.last().contains("""{"text":"hi","images":[{"data":"QUJD","mimeType":"image/png"}]}"""))
    }

    @Test fun badTokenAndUnreachableGiveReadableErrors() {
        serve("/v1/info" to { "{}" })
        try { RemoteDshClient(url, "wrong").info(); fail() } catch (e: RemoteException) { assertTrue(e.message!!.contains("token")); assertEquals(401, e.code) }
        server.stop(0)
        try { RemoteDshClient(url, "tok").info(); fail() } catch (e: RemoteException) { assertTrue(e.message!!.startsWith("Can't reach the PC")) }
    }

    @Test fun streamParsesEventsInOrder() {
        val sse = listOf(
            """{"type":"status","status":"idle"}""",
            """{"type":"user","text":"run it","seq":1}""",
            """{"type":"assistant","step":1,"reasoning":"hmm","text":"","toolCalls":[{"id":"c1","name":"bash","arguments":"{\"command\":\"ls\"}"}],"usage":{"input":10,"output":2,"cached":4},"seq":2}""",
            """{"type":"approval","requestId":"req_1","toolName":"bash","callId":"c1","reason":"needs access"}""",
            """{"type":"tool_result","callId":"c1","text":"a.txt","isError":false,"seq":3}""",
            """{"type":"turn_end","reason":"completed","seq":4}""",
        ).joinToString("") { "data: $it\n\n" }
        serve("/v1/sessions/a/events" to { sse })
        val got = mutableListOf<Pair<Int, RemoteEvent>>()
        runBlocking { RemoteDshClient(url, "tok").stream("a", 0) { s, e -> got += s to e } }
        assertEquals(6, got.size)
        assertEquals(RemoteEvent.User("run it"), got[1].second)
        assertEquals(RemoteEvent.Approval("req_1", "bash", "c1", "needs access"), got[3].second)
        assertTrue(seen.last().contains("after=0"))

        // The transcript turns them into the messages the chat screen already draws.
        val t = RemoteTranscript()
        got.forEach { (s, e) -> t.apply(s, e) }
        assertEquals(listOf("user", "assistant", "tool"), t.messages.map { it.role })
        assertEquals("bash", t.messages[1].toolCalls!!.single().function.name)
        assertEquals("hmm", t.messages[1].reasoningContent)
        assertEquals("c1", t.messages[2].toolCallId)
        assertEquals(4, t.lastSeq)
        assertEquals(10L, t.inputTokens); assertEquals(4L, t.cachedTokens)
        assertEquals("""{"command":"ls"}""", t.callFor("c1")!!.function.arguments)
    }

    @Test fun transcriptIgnoresEventsItAlreadyHasAfterAReconnect() {
        val t = RemoteTranscript()
        assertTrue(t.apply(1, RemoteEvent.User("a")))
        assertTrue(t.apply(2, RemoteEvent.Assistant("", "hello", emptyList(), 0, 0, 0)))
        assertFalse(t.apply(2, RemoteEvent.Assistant("", "hello", emptyList(), 0, 0, 0)))
        assertFalse(t.apply(1, RemoteEvent.User("a")))
        assertEquals(2, t.messages.size)
        assertTrue(t.apply(0, RemoteEvent.Status(true).let { RemoteEvent.TurnEnd("error", "boom") })) // live-only (seq 0) events are always applied
        assertTrue(t.messages.last().content!!.contains("boom"))
    }

    @Test fun cancellingTheCollectorClosesAnOpenStream() {
        // A server that sends one event and then keeps the connection open, like the real bridge.
        val release = CompletableDeferred<Unit>()
        server.createContext("/v1/sessions/a/events") { ex ->
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.write("data: {\"type\":\"status\",\"status\":\"running\"}\n\n".toByteArray()); ex.responseBody.flush()
            Thread.sleep(3000); runCatching { ex.close() }
        }
        server.start()
        runBlocking {
            withTimeout(2000) {
                val first = CompletableDeferred<RemoteEvent>()
                val job = launch { RemoteDshClient(url, "tok").stream("a", 0) { _, e -> first.complete(e) } }
                assertEquals(RemoteEvent.Status(true), first.await())
                job.cancel(); job.join()
            }
        }
        release.complete(Unit)
        assertNotNull(seen) // reached without hanging
    }

    @Test fun pairingAcceptsTheBridgeLinkOrABareAddress() {
        assertEquals(RemotePairing.Pair("http://100.64.0.5:8787", "ab12"), RemotePairing.parse("opencrow-remote://100.64.0.5:8787/?token=ab12&tls=0"))
        assertEquals(RemotePairing.Pair("https://pc.example.com:443", "x"), RemotePairing.parse("opencrow-remote://pc.example.com:443/?token=x&tls=1"))
        assertEquals(RemotePairing.Pair("http://192.168.1.4:8787", null), RemotePairing.parse("192.168.1.4:8787"))
        assertEquals(RemotePairing.Pair("https://pc.local", null), RemotePairing.parse("https://pc.local/"))
        assertEquals(null, RemotePairing.parse("not an address"))
        assertEquals(null, RemotePairing.parse(""))
    }
}
