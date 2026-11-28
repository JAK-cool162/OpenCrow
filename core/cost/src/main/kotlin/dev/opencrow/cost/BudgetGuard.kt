package dev.opencrow.cost

sealed interface BudgetVerdict {
    data object Ok : BudgetVerdict

    /** Spend passed the warning fraction of the limit. */
    data class Warn(val spentUsd: Double, val limitUsd: Double) : BudgetVerdict

    /** Spend reached the limit: the runtime must not send another request. */
    data class Stop(val spentUsd: Double, val limitUsd: Double) : BudgetVerdict

    /**
     * Later turns of a session are missing the cache. This is the failure that made
     * other mobile harnesses expensive: the request prefix changes every turn
     * (new session per message, history re-pasted into the prompt), so every
     * turn is billed at the full miss price.
     */
    data class CacheBroken(val sessionId: String, val hitRate: Double) : BudgetVerdict
}

/**
 * Hard spending limit plus cache-health check, consulted before every request.
 *
 * @param limitUsd hard stop for total spend.
 * @param warnFraction fraction of [limitUsd] at which to warn.
 * @param minHitRate minimum acceptable cache hit rate for a session's later turns.
 * @param warmupTurns turns per session before the hit rate is judged (the first turn is always a miss).
 */
class BudgetGuard(
    private val ledger: CostLedger,
    private val limitUsd: Double,
    private val warnFraction: Double = 0.8,
    private val minHitRate: Double = 0.5,
    private val warmupTurns: Int = 2,
) {
    init {
        require(limitUsd > 0) { "limitUsd must be > 0" }
        require(warnFraction in 0.0..1.0) { "warnFraction must be in 0..1" }
    }

    /** Verdicts for a request about to be sent in [sessionId], most severe first. */
    fun check(sessionId: String): List<BudgetVerdict> {
        val verdicts = mutableListOf<BudgetVerdict>()
        val spent = ledger.totalCostUsd()
        when {
            spent >= limitUsd -> verdicts += BudgetVerdict.Stop(spent, limitUsd)
            spent >= limitUsd * warnFraction -> verdicts += BudgetVerdict.Warn(spent, limitUsd)
        }
        val later = ledger.turns(sessionId).drop(warmupTurns - 1).map { it.usage }
        if (later.isNotEmpty()) {
            val rate = later.fold(Usage.ZERO) { a, u -> a + u }.cacheHitRate
            if (rate < minHitRate) verdicts += BudgetVerdict.CacheBroken(sessionId, rate)
        }
        return verdicts.ifEmpty { listOf(BudgetVerdict.Ok) }
    }

    fun mayProceed(sessionId: String): Boolean = check(sessionId).none { it is BudgetVerdict.Stop }
}
