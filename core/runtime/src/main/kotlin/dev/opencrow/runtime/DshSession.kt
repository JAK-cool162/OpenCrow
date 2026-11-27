package dev.opencrow.runtime

import dev.opencrow.cost.BudgetGuard
import dev.opencrow.cost.BudgetVerdict

/** Line-oriented channel to a running `dsh --profile sdk` process (stdin/stdout). */
interface LineTransport {
    fun send(line: String)
}

/** Why a prompt was not sent. */
class PromptBlocked(val reason: String) : Exception(reason)

/**
 * One project's long-lived dsh session.
 *
 * Cache rules this class enforces:
 *  1. The dsh process stays alive between messages. One `initialize` per process.
 *  2. Every message goes to the same session id ([SessionRegistry]).
 *  3. After a process restart, the session is resumed (`session/resume`), not recreated.
 *  4. Prompts carry only the new user text ([PromptPolicy]).
 *  5. Nothing is sent once the budget is spent ([BudgetGuard]).
 */
class DshSession(
    private val projectId: String,
    private val transport: LineTransport,
    private val registry: SessionRegistry,
    private val guard: BudgetGuard,
    private val policy: PromptPolicy = PromptPolicy(),
    private val config: Config,
) {
    data class Config(
        val cwd: String,
        val provider: String,
        val model: String,
        /** Fixed zone keeps the prompt envelope stable from turn to turn. */
        val timeZone: String? = null,
        val maxTokens: Int? = null,
    )

    private var nextId = 1
    private var initialized = false
    private var resumed = false

    val sessionId: String get() = registry.sessionFor(projectId).first

    /** Validates and sends one user message. Returns the warnings that applied, if any. */
    fun prompt(text: String): List<BudgetVerdict> {
        (policy.check(text) as? PromptPolicy.Result.Rejected)?.let { throw PromptBlocked(it.reason) }
        val (id, existing) = registry.sessionFor(projectId)
        val verdicts = guard.check(id)
        verdicts.filterIsInstance<BudgetVerdict.Stop>().firstOrNull()?.let {
            throw PromptBlocked("budget reached: spent $%.4f of $%.4f".format(it.spentUsd, it.limitUsd))
        }
        ensureInitialized()
        if (existing && !resumed) {
            transport.send(DshProtocol.request(nextId++, DshProtocol.SESSION_RESUME, DshProtocol.resumeParams(id)))
        }
        resumed = true
        transport.send(DshProtocol.request(nextId++, DshProtocol.SESSION_PROMPT, DshProtocol.promptParams(id, text, config.timeZone)))
        return verdicts.filter { it != BudgetVerdict.Ok }
    }

    /** Call when the dsh process died and a new one was attached to [transport]. */
    fun onProcessRestarted() {
        initialized = false
        resumed = false
    }

    fun shutdown() {
        if (initialized) transport.send(DshProtocol.request(nextId++, DshProtocol.SHUTDOWN))
        initialized = false
    }

    private fun ensureInitialized() {
        if (initialized) return
        transport.send(
            DshProtocol.request(
                nextId++,
                DshProtocol.INITIALIZE,
                DshProtocol.initializeParams(config.cwd, config.provider, config.model, config.maxTokens),
            ),
        )
        initialized = true
    }
}
