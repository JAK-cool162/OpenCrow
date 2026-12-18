package dev.opencrow.agent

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

class CompactionTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Replies from a queue; reports a big prompt so the agent thinks the context is full. */
    private class Llm(val replies: ArrayDeque<ChatMessage>, val promptTokens: Long, val overflowFirst: Boolean = false) : LlmClient {
        val requests = mutableListOf<List<ChatMessage>>()
        var overflowed = false
        override fun complete(sessionId: String, model: String, messages: List<ChatMessage>, tools: JsonArray, cancel: CancelToken, onDelta: (LlmDelta) -> Unit): LlmResponse {
            requests += messages
            if (overflowFirst && !overflowed && messages.last().content != Compaction.INSTRUCTION) {
                overflowed = true
                throw LlmException("HTTP 400: This model's maximum context length is 1048576 tokens", 400)
            }
            return LlmResponse(replies.removeFirst(), Usage(promptTokens, 0, 10), "stop")
        }
    }

    private val ledger = CostLedger(Pricer { _, _ -> PriceTable(0.1, 1.0, 2.0) })

    private fun history(store: ConversationStore) {
        store.append(ChatMessage.system("sys"))
        repeat(6) { i ->
            store.append(ChatMessage.user("question $i " + "q".repeat(400)))
            store.append(ChatMessage("assistant", "answer $i " + "a".repeat(400)))
        }
    }

    private fun agent(store: ConversationStore, llm: LlmClient, compaction: Compaction) =
        Agent(store, llm, Workspace(tmp.newFolder()), ledger, null, { true }, { "m" }, "sys", compaction = compaction)

    @Test fun summarisesOldHistoryWithACachedPrefixAndKeepsTheTail() {
        val store = ConversationStore(tmp.newFolder("chat"))
        history(store)
        ledger.record(store.sessionId, Usage(0, 5_000, 0), "m") // last request was big
        val before = store.messages()
        val llm = Llm(ArrayDeque(listOf(ChatMessage("assistant", "SUMMARY: user asked 6 questions"), ChatMessage("assistant", "fresh answer"))), 100)
        val events = mutableListOf<AgentEvent>()
        runBlocking { agent(store, llm, Compaction(thresholdTokens = 1_000, retainTokens = 300)).send("new question") { events += it } }

        // The summary request is the previous history unchanged plus one instruction at the end.
        val summaryReq = llm.requests[0]
        assertEquals(before + ChatMessage.user("new question"), summaryReq.dropLast(1))
        assertEquals(Compaction.INSTRUCTION, summaryReq.last().content)

        val after = store.messages()
        assertEquals("system", after[0].role)
        assertTrue(Compaction.isSummary(after[1]))
        assertTrue(after[1].content!!.contains("SUMMARY: user asked 6 questions"))
        assertEquals("user", after[2].role) // tail starts at a user message
        assertEquals("new question", after[after.size - 2].content)
        assertEquals("fresh answer", after.last().content)
        assertTrue(after.size < before.size)
        // The next request starts from the rebuilt history.
        assertEquals(after.dropLast(1), llm.requests[1])
        assertTrue(events.any { it is AgentEvent.Compacted && it.summarised })
        // The full history is archived, and the summary's cost is recorded under the chat.
        assertTrue(File(tmp.root, "chat/conversation-archive-1.jsonl").readText().contains("question 0"))
        assertTrue(ledger.turnsIncludingChildren(store.sessionId).any { it.sessionId.endsWith(":compact") })
    }

    @Test fun pruningAloneIsEnoughWhenToolOutputIsTheBulk() {
        val store = ConversationStore(tmp.newFolder("chat"))
        store.append(ChatMessage.system("sys"))
        store.append(ChatMessage.user("look"))
        store.append(ChatMessage("assistant", "", toolCalls = listOf(ToolCall("c", function = FunctionCall("read", "{}")))))
        store.append(ChatMessage.tool("c", "x".repeat(20_000)))
        store.append(ChatMessage("assistant", "done"))
        val llm = Llm(ArrayDeque(listOf(ChatMessage("assistant", "ok"))), 100)
        val events = mutableListOf<AgentEvent>()
        runBlocking { agent(store, llm, Compaction(thresholdTokens = 3_000, retainTokens = 500)).send("next") { events += it } }
        val tool = store.messages().first { it.role == "tool" }.content!!
        assertTrue(tool.length < 6_000)
        assertTrue(tool.contains("chars pruned"))
        assertTrue(events.any { it is AgentEvent.Compacted && !it.summarised })
        assertEquals(1, llm.requests.size) // no summary request needed
    }

    @Test fun belowThresholdNothingChanges() {
        val store = ConversationStore(tmp.newFolder("chat"))
        history(store)
        val before = store.messages()
        val llm = Llm(ArrayDeque(listOf(ChatMessage("assistant", "ok"))), 100)
        runBlocking { agent(store, llm, Compaction()).send("hi") {} }
        assertEquals(before + ChatMessage.user("hi") + ChatMessage("assistant", "ok"), store.messages())
        assertFalse(File(tmp.root, "chat/conversation-archive-1.jsonl").exists())
    }

    @Test fun contextOverflowCompactsAndRetriesOnce() {
        val store = ConversationStore(tmp.newFolder("chat"))
        history(store)
        val llm = Llm(ArrayDeque(listOf(ChatMessage("assistant", "SUMMARY"), ChatMessage("assistant", "worked"))), 100, overflowFirst = true)
        val events = mutableListOf<AgentEvent>()
        runBlocking { agent(store, llm, Compaction(thresholdTokens = 10_000_000, retainTokens = 300)).send("hi") { events += it } }
        assertEquals("worked", store.messages().last().content)
        assertTrue(events.none { it is AgentEvent.Failed })
        assertTrue(Compaction.isSummary(store.messages()[1]))
    }
}
