package dev.opencrow.cost

/** One recorded model request inside a session. */
data class TurnRecord(val sessionId: String, val turnIndex: Int, val usage: Usage, val costUsd: Double)

/**
 * Running record of what every session has cost, request by request.
 * Thread-safe: the agent records from a worker thread while the UI reads totals.
 */
class CostLedger(private val prices: PriceTable) {
    private val records = mutableListOf<TurnRecord>()

    @Synchronized
    fun record(sessionId: String, usage: Usage): TurnRecord {
        val index = records.count { it.sessionId == sessionId }
        return TurnRecord(sessionId, index, usage, prices.costUsd(usage)).also { records += it }
    }

    @Synchronized
    fun turns(sessionId: String): List<TurnRecord> = records.filter { it.sessionId == sessionId }

    @Synchronized
    fun totalUsage(): Usage = records.fold(Usage.ZERO) { acc, r -> acc + r.usage }

    @Synchronized
    fun totalCostUsd(): Double = records.sumOf { it.costUsd }

    @Synchronized
    fun sessionCostUsd(sessionId: String): Double = turns(sessionId).sumOf { it.costUsd }

    /** What the same tokens would have cost with no cache at all: shows the money caching saved (or failed to). */
    @Synchronized
    fun uncachedCostUsd(): Double {
        val u = totalUsage()
        return prices.costUsd(Usage(0, u.inputTokens, u.outputTokens))
    }
}
