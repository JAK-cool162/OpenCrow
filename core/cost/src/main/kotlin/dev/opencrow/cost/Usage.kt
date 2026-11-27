package dev.opencrow.cost

/**
 * Token usage of one model request, as reported by the provider.
 *
 * DeepSeek reports `prompt_cache_hit_tokens` and `prompt_cache_miss_tokens`
 * separately; cache hits are billed at a fraction of the miss price. Keeping
 * the two apart is the whole point: a total input count hides a broken cache.
 */
data class Usage(
    val cacheHitTokens: Long,
    val cacheMissTokens: Long,
    val outputTokens: Long,
) {
    init {
        require(cacheHitTokens >= 0 && cacheMissTokens >= 0 && outputTokens >= 0) { "token counts must be >= 0" }
    }

    val inputTokens: Long get() = cacheHitTokens + cacheMissTokens

    /** Fraction of input tokens served from cache, 0.0 when there was no input. */
    val cacheHitRate: Double get() = if (inputTokens == 0L) 0.0 else cacheHitTokens.toDouble() / inputTokens

    operator fun plus(other: Usage) = Usage(
        cacheHitTokens + other.cacheHitTokens,
        cacheMissTokens + other.cacheMissTokens,
        outputTokens + other.outputTokens,
    )

    companion object {
        val ZERO = Usage(0, 0, 0)
    }
}

/**
 * Prices in USD per one million tokens. Supplied by the user from their
 * provider's current price page: prices change, so none are hardcoded.
 */
data class PriceTable(
    val inputCacheHitPerMillion: Double,
    val inputCacheMissPerMillion: Double,
    val outputPerMillion: Double,
) {
    fun costUsd(usage: Usage): Double =
        (usage.cacheHitTokens * inputCacheHitPerMillion +
            usage.cacheMissTokens * inputCacheMissPerMillion +
            usage.outputTokens * outputPerMillion) / 1_000_000.0
}
