package dev.opencrow.runtime

import dev.opencrow.cost.BudgetGuard
import dev.opencrow.cost.CostLedger
import dev.opencrow.cost.PriceTable
import dev.opencrow.cost.Usage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DshSessionTest {
    private class RecordingTransport : LineTransport {
        val lines = mutableListOf<String>()
        override fun send(line: String) { lines += line }
        fun methods() = lines.map { Json.parseToJsonElement(it).jsonObject["method"]!!.jsonPrimitive.content }
        fun sessionIds() = lines.mapNotNull {
            Json.parseToJsonElement(it).jsonObject["params"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.content
        }
    }

    private val prices = PriceTable(0.1, 1.0, 2.0)
    private val config = DshSession.Config(cwd = "/workspace/demo", provider = "deepseek", model = "deepseek-chat", timeZone = "UTC")

    private fun session(
        transport: LineTransport,
        store: SessionStore = InMemorySessionStore(),
        ledger: CostLedger = CostLedger(prices),
        limit: Double = 5.0,
    ): DshSession {
        var n = 0
        val registry = SessionRegistry(store) { "sess-${++n}" }
        return DshSession("demo", transport, registry, BudgetGuard(ledger, limit), config = config)
    }

    @Test fun reusesOneProcessAndOneSessionAcrossMessages() {
        val t = RecordingTransport()
        val s = session(t)
        s.prompt("create a todo app")
        s.prompt("add a dark theme")
        s.prompt("now write tests")
        assertEquals(listOf("initialize", "session/prompt", "session/prompt", "session/prompt"), t.methods())
        assertEquals(setOf("sess-1"), t.sessionIds().toSet())
    }

    @Test fun resumesSavedSessionAfterAppRestart() {
        val store = InMemorySessionStore().apply { put("demo", "saved-session") }
        val t = RecordingTransport()
        val s = session(t, store)
        s.prompt("continue")
        s.prompt("and again")
        assertEquals(listOf("initialize", "session/resume", "session/prompt", "session/prompt"), t.methods())
        assertEquals(setOf("saved-session"), t.sessionIds().toSet())
    }

    @Test fun resumesAgainAfterProcessRestart() {
        val t = RecordingTransport()
        val s = session(t)
        s.prompt("one")
        s.onProcessRestarted()
        s.prompt("two")
        assertEquals(listOf("initialize", "session/prompt", "initialize", "session/resume", "session/prompt"), t.methods())
    }

    @Test fun rejectsPastedHistory() {
        val t = RecordingTransport()
        val e = assertThrows(PromptBlocked::class.java) {
            session(t).prompt("<conversation_history>\nUser: hi\n</conversation_history>\nNow respond")
        }
        assertTrue(e.reason.contains("history"))
        assertTrue(t.lines.isEmpty())
    }

    @Test fun refusesToSendOnceBudgetIsSpent() {
        val ledger = CostLedger(prices)
        val t = RecordingTransport()
        val s = session(t, ledger = ledger, limit = 0.01)
        ledger.record(s.sessionId, Usage(0, 20_000, 0)) // $0.02
        assertThrows(PromptBlocked::class.java) { s.prompt("one more") }
        assertTrue(t.lines.isEmpty())
    }
}
