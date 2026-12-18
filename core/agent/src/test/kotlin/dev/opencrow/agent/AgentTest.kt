package dev.opencrow.agent

import dev.opencrow.cost.BudgetGuard
import dev.opencrow.cost.CostLedger
import dev.opencrow.cost.PriceTable
import dev.opencrow.cost.Pricer
import dev.opencrow.cost.Usage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Scripted model: returns queued responses and records every request it got. */
    private class FakeLlm(vararg replies: ChatMessage) : LlmClient {
        val queue = ArrayDeque(replies.toList())
        val requests = mutableListOf<List<String>>()
        val toolPayloads = mutableListOf<String>()
        val sessionIds = mutableListOf<String>()
        override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
            requests += messages.map(RequestBody::wireMessage)
            toolPayloads += tools.toString()
            sessionIds += sessionId
            val reply = queue.removeFirst()
            reply.content?.let { onDelta(LlmDelta.Text(it)) }
            return LlmResponse(reply, Usage(0, 1000, 50), "stop")
        }
    }

    private fun assistant(text: String) = ChatMessage("assistant", text)
    private fun callTool(id: String, name: String, args: String) =
        ChatMessage("assistant", "", toolCalls = listOf(ToolCall(id, function = FunctionCall(name, args))))

    private val prices = Pricer { _, _ -> PriceTable(0.1, 1.0, 2.0) }

    private fun agent(dir: File, llm: LlmClient, approve: Boolean = true, ledger: CostLedger = CostLedger(prices), limit: Double = 100.0) = Agent(
        store = ConversationStore(File(dir, "conv")),
        llm = llm,
        workspace = Workspace(File(dir, "ws")),
        ledger = ledger,
        guard = BudgetGuard(ledger, limit),
        approver = { approve },
        model = { "deepseek-flash" },
        systemPrompt = Agent.defaultSystemPrompt("demo"),
    )

    private fun runTurn(a: Agent, text: String): List<AgentEvent> {
        val events = mutableListOf<AgentEvent>()
        runBlocking { a.send(text) { events += it } }
        return events
    }

    private fun assertEachRequestExtendsThePrevious(requests: List<List<String>>) {
        for (i in 1 until requests.size) {
            val prev = requests[i - 1]
            val next = requests[i]
            assertTrue("request $i is shorter than request ${i - 1}", next.size > prev.size)
            assertEquals("request $i rewrote earlier messages", prev, next.subList(0, prev.size))
        }
    }

    @Test fun everyRequestIsAPrefixExtensionOfTheLast() {
        val dir = tmp.newFolder()
        val llm = FakeLlm(
            callTool("c1", "write_file", """{"path":"a.txt","content":"hello"}"""),
            callTool("c2", "read_file", """{"path":"a.txt"}"""),
            assistant("done"),
            assistant("second answer"),
        )
        val a = agent(dir, llm)
        runTurn(a, "make a file")
        runTurn(a, "thanks")
        assertEquals(4, llm.requests.size)
        assertEachRequestExtendsThePrevious(llm.requests)
        assertEquals(1, llm.toolPayloads.toSet().size)
        assertEquals(1, llm.sessionIds.toSet().size)
        assertEquals("hello", File(dir, "ws/a.txt").readText())
    }

    @Test fun prefixSurvivesAppRestart() {
        val dir = tmp.newFolder()
        val first = FakeLlm(assistant("hi"))
        runTurn(agent(dir, first), "hello")
        val second = FakeLlm(assistant("again"))
        runTurn(agent(dir, second), "still there?") // new Agent + store, same files
        assertEachRequestExtendsThePrevious(first.requests + second.requests)
        assertEquals(first.sessionIds.single(), second.sessionIds.single())
    }

    @Test fun systemPromptIsSentOnceAndFirst() {
        val dir = tmp.newFolder()
        val llm = FakeLlm(assistant("a"), assistant("b"))
        val a = agent(dir, llm)
        runTurn(a, "one")
        runTurn(a, "two")
        val roles = ConversationStore(File(dir, "conv")).messages().map { it.role }
        assertEquals(listOf("system", "user", "assistant", "user", "assistant"), roles)
    }

    @Test fun declinedActionIsReportedToTheModel() {
        val dir = tmp.newFolder()
        val llm = FakeLlm(callTool("c1", "run_shell", """{"command":"echo hi"}"""), assistant("ok"))
        runTurn(agent(dir, llm, approve = false), "run it")
        val toolMsg = ConversationStore(File(dir, "conv")).messages().first { it.role == "tool" }
        assertTrue(toolMsg.content!!.contains("declined"))
    }

    @Test fun repairsAToolRoundCutOffByAppDeath() {
        val dir = tmp.newFolder()
        val store = ConversationStore(File(dir, "conv"))
        store.append(ChatMessage.system("s"))
        store.append(ChatMessage.user("u"))
        store.append(callTool("c9", "run_shell", """{"command":"sleep 100"}""")) // app died here
        val llm = FakeLlm(assistant("recovered"))
        runTurn(agent(dir, llm), "are you there?")
        val msgs = llm.requests.single()
        assertTrue(msgs[3].contains("\"tool_call_id\":\"c9\""))
        assertTrue(msgs[4].contains("are you there?"))
    }

    @Test fun announcesTheUserMessageBeforeTheFirstReply() {
        val events = runTurn(agent(tmp.newFolder(), FakeLlm(assistant("hi"))), "hello there")
        val added = events.indexOfFirst { it is AgentEvent.UserMessageAdded }
        val stepped = events.indexOfFirst { it is AgentEvent.StepCompleted }
        assertTrue("no UserMessageAdded", added >= 0)
        assertTrue("announced after the reply", added < stepped)
        assertEquals(listOf("hello there"), (events[added] as AgentEvent.UserMessageAdded).texts)
    }

    @Test fun stopsAtSpendingLimit() {
        val dir = tmp.newFolder()
        val ledger = CostLedger(prices)
        val a = agent(dir, FakeLlm(assistant("x")), ledger = ledger, limit = 0.001)
        ledger.record(ConversationStore(File(dir, "conv")).sessionId, Usage(0, 10_000, 0), "m")
        val events = runTurn(a, "hi")
        assertTrue(events.any { it is AgentEvent.Failed && it.message.contains("Spending limit") })
    }

    @Test fun reasoningIsAlwaysSentBack() {
        // DeepSeek concatenates past reasoning into the context when tools are present, and caches
        // up to the end of the model's output: dropping it would break the prefix at that message.
        val withTools = ChatMessage("assistant", "", reasoningContent = "think", toolCalls = listOf(ToolCall("c", function = FunctionCall("list_dir", "{}"))))
        val plain = ChatMessage("assistant", "answer", reasoningContent = "think")
        assertTrue(RequestBody.wireMessage(withTools).contains("\"reasoning_content\":\"think\""))
        assertTrue(RequestBody.wireMessage(plain).contains("\"reasoning_content\":\"think\""))
    }

    @Test fun nextRequestRepeatsTheModelsWholeOutput() {
        // Request N+1 must start with request N's messages followed by the reply exactly as generated.
        val dir = tmp.newFolder()
        val reply = ChatMessage("assistant", "hello", reasoningContent = "user greeted me")
        val llm = FakeLlm(reply, assistant("second"))
        val a = agent(dir, llm)
        runTurn(a, "hi")
        runTurn(a, "again")
        val second = llm.requests[1]
        assertEquals(RequestBody.wireMessage(reply), second[2])
    }

    @Test fun thinkingLevelGoesOutsideMessages() {
        val msgs = listOf(ChatMessage.user("hi"))
        val off = RequestBody.build("m", msgs, Workspace.DEFINITIONS, effort = "off")
        val low = RequestBody.build("m", msgs, Workspace.DEFINITIONS, effort = "low")
        assertTrue(off.contains("\"thinking\":{\"type\":\"disabled\"}"))
        assertTrue(low.contains("\"reasoning_effort\":\"low\""))
        // Our message bytes are identical whatever the level.
        val prefix = off.substringBefore(",\"tools\":")
        assertEquals(prefix, low.substringBefore(",\"tools\":"))
    }

    @Test fun retriesNetworkDropsWithTheSameRequest() {
        val dir = tmp.newFolder()
        var calls = 0
        val seen = mutableListOf<List<String>>()
        val flaky = object : LlmClient {
            override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
                seen += messages.map(RequestBody::wireMessage)
                calls++
                onDelta(LlmDelta.Text("partial"))
                if (calls < 3) throw LlmException("network error: Software caused connection abort")
                return LlmResponse(assistant("ok"), Usage(0, 10, 1), "stop")
            }
        }
        val ledger = CostLedger(prices)
        val a = Agent(ConversationStore(File(dir, "conv")), flaky, Workspace(File(dir, "ws")), ledger, BudgetGuard(ledger, 100.0),
            { true }, { "deepseek-flash" }, "sys", retryDelaysMs = listOf(1, 1, 1))
        val events = runTurn(a, "hi")
        assertEquals(3, calls)
        assertEquals(1, seen.toSet().size) // identical request every time
        assertEquals(2, events.count { it is AgentEvent.Retrying })
        assertFalse(events.any { it is AgentEvent.Failed })
    }

    @Test fun doesNotRetryBadKey() {
        val dir = tmp.newFolder()
        var calls = 0
        val bad = object : LlmClient {
            override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
                calls++; throw LlmException("HTTP 401", 401)
            }
        }
        val ledger = CostLedger(prices)
        val a = Agent(ConversationStore(File(dir, "conv")), bad, Workspace(File(dir, "ws")), ledger, null, { true }, { "m" }, "sys", retryDelaysMs = listOf(1, 1))
        val events = runTurn(a, "hi")
        assertEquals(1, calls)
        assertTrue(events.any { it is AgentEvent.Failed && it.message.contains("API key") })
    }

    @Test fun userImagesAreSentAsContentPartsAndStayInTheHistory() {
        val dir = tmp.newFolder()
        val llm = FakeLlm(assistant("I see a crow."), assistant("Still the crow."))
        val a = agent(dir, llm)
        runBlocking { a.send("what is this?", listOf("data:image/jpeg;base64,AAAA")) {} }
        runTurn(a, "and now?")
        val first = llm.requests[0].last { it.contains("\"user\"") }
        assertEquals("""{"role":"user","content":[{"type":"text","text":"what is this?"},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,AAAA"}}]}""", first)
        assertEquals(first, llm.requests[1][1]) // repeated unchanged in the next request: stays cached
    }
}
