package dev.opencrow.cost

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneOffset

/** Price of a request for a model at a moment in time. */
fun interface Pricer {
    fun price(model: String, at: Instant): PriceTable
}

/**
 * DeepSeek's published API prices, built in so the user only needs an API key.
 *
 * Source: https://api-docs.deepseek.com/quick_start/pricing (read 2026-11-27).
 * Peak hours are 01:00–04:00 and 06:00–10:00 UTC, Monday to Friday; all other hours
 * are off-peak at half price. Chinese public holidays are also off-peak, but they
 * aren't tracked here, so holidays are charged at peak price (overestimates, never under).
 * Unknown models are priced as the most expensive known model, for the same reason.
 */
object DeepSeekPricing : Pricer {
    const val FLASH = "deepseek-flash"
    const val PRO = "deepseek-v4-pro"

    /** Peak prices, USD per 1M tokens. */
    private val FLASH_PEAK = PriceTable(inputCacheHitPerMillion = 0.006, inputCacheMissPerMillion = 0.3, outputPerMillion = 1.2)
    private val PRO_PEAK = PriceTable(inputCacheHitPerMillion = 0.044, inputCacheMissPerMillion = 1.32, outputPerMillion = 3.96)

    /** Legacy names DeepSeek still accepts and bills at the Flash price. */
    private val FLASH_ALIASES = setOf(FLASH, "deepseek-v4-flash", "deepseek-v4-flash-vision-exp")

    fun peakPrices(model: String): PriceTable = if (model.trim().lowercase() in FLASH_ALIASES) FLASH_PEAK else PRO_PEAK

    fun isPeak(at: Instant): Boolean {
        val t = at.atOffset(ZoneOffset.UTC)
        if (t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY) return false
        val h = t.hour
        return h in 1..3 || h in 6..9
    }

    override fun price(model: String, at: Instant): PriceTable {
        val peak = peakPrices(model)
        return if (isPeak(at)) peak else PriceTable(
            peak.inputCacheHitPerMillion / 2,
            peak.inputCacheMissPerMillion / 2,
            peak.outputPerMillion / 2,
        )
    }
}
