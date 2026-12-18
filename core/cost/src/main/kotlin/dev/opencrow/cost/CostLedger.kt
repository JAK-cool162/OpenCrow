package dev.opencrow.cost

import java.time.Instant

/** One recorded model request inside a session. */
data class TurnRecord(
    val sessionId: String,
    val turnIndex: Int,
    val model: String,
    val at: Instant,
    val usage: Usage,
    val costUsd: Double,
    /** What the same tokens would have cost if none had been served from cache. */
    val uncachedCostUsd: Double,
    /** Provider's response id, used to drop duplicate records. */
    val requestId: String? = null,
)

/**
 * Running record of what every session has cost, request by request. Each request
 * is priced for its own model and time (DeepSeek's off-peak discount).
 * Thread-safe: the agent records from a worker thread while the UI reads totals.
 */
class CostLedger(private val pricer: Pricer = DeepSeekPricing) {
    private val records = mutableListOf<TurnRecord>()

    @Synchronized
    fun record(sessionId: String, usage: Usage, model: String, at: Instant = Instant.now(), requestId: String? = null): TurnRecord {
        if (requestId != null) records.firstOrNull { it.requestId == requestId }?.let { return it }
        val prices = pricer.price(model, at)
        val index = records.count { it.sessionId == sessionId }
        val uncached = prices.costUsd(Usage(0, usage.inputTokens, usage.outputTokens))
        return TurnRecord(sessionId, index, model, at, usage, prices.costUsd(usage), uncached, requestId).also { records += it }
    }

    @Synchronized
    fun turns(sessionId: String): List<TurnRecord> = records.filter { it.sessionId == sessionId }

    /** A chat's requests plus everything filed under it ("<session>:title", "<session>:sub:1", ...). */
    @Synchronized
    fun turnsIncludingChildren(sessionId: String): List<TurnRecord> =
        records.filter { it.sessionId == sessionId || it.sessionId.startsWith("$sessionId:") }

    @Synchronized
    fun totalUsage(): Usage = records.fold(Usage.ZERO) { acc, r -> acc + r.usage }

    @Synchronized
    fun totalCostUsd(): Double = records.sumOf { it.costUsd }

    @Synchronized
    fun sessionCostUsd(sessionId: String): Double = turns(sessionId).sumOf { it.costUsd }

    /** What all recorded tokens would have cost with no cache: shows what caching saved. */
    @Synchronized
    fun uncachedCostUsd(): Double = records.sumOf { it.uncachedCostUsd }
}
