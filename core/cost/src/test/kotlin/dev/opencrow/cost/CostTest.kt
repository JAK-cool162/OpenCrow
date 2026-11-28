package dev.opencrow.cost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CostTest {
    // Round example numbers for the tests, not real provider prices.
    private val prices = PriceTable(inputCacheHitPerMillion = 0.1, inputCacheMissPerMillion = 1.0, outputPerMillion = 2.0)
    private val fixed = Pricer { _, _ -> prices }

    private fun CostLedger.record(sessionId: String, usage: Usage) = record(sessionId, usage, "m")

    @Test fun pricesHitsAndMissesSeparately() {
        val cost = prices.costUsd(Usage(cacheHitTokens = 1_000_000, cacheMissTokens = 1_000_000, outputTokens = 500_000))
        assertEquals(0.1 + 1.0 + 1.0, cost, 1e-9)
    }

    @Test fun ledgerShowsSavingsFromCache() {
        val ledger = CostLedger(fixed)
        ledger.record("s", Usage(0, 40_000, 500))
        ledger.record("s", Usage(40_000, 1_000, 500))
        assertTrue(ledger.uncachedCostUsd() > ledger.totalCostUsd())
        assertEquals(1, ledger.turns("s").last().turnIndex)
    }

    @Test fun stopsAtLimit() {
        val ledger = CostLedger(fixed)
        val guard = BudgetGuard(ledger, limitUsd = 0.05)
        ledger.record("s", Usage(0, 60_000, 0)) // $0.06
        assertFalse(guard.mayProceed("s"))
        assertTrue(guard.check("s").first() is BudgetVerdict.Stop)
    }

    @Test fun warnsBeforeLimit() {
        val ledger = CostLedger(fixed)
        val guard = BudgetGuard(ledger, limitUsd = 1.0, warnFraction = 0.5)
        ledger.record("s", Usage(0, 600_000, 0)) // $0.60
        assertTrue(guard.check("s").any { it is BudgetVerdict.Warn })
        assertTrue(guard.mayProceed("s"))
    }

    @Test fun firstTurnMissIsNotACacheFailure() {
        val ledger = CostLedger(fixed)
        ledger.record("s", Usage(0, 40_000, 100))
        assertEquals(listOf(BudgetVerdict.Ok), BudgetGuard(ledger, limitUsd = 10.0).check("s"))
    }

    @Test fun detectsHistoryReplayPattern() {
        // Every turn re-sends a growing, uncached prompt: the pattern that costs ~14x.
        val ledger = CostLedger(fixed)
        ledger.record("s", Usage(0, 10_000, 200))
        ledger.record("s", Usage(500, 20_000, 200))
        ledger.record("s", Usage(500, 30_000, 200))
        val broken = BudgetGuard(ledger, limitUsd = 10.0).check("s").filterIsInstance<BudgetVerdict.CacheBroken>()
        assertEquals(1, broken.size)
        assertTrue(broken[0].hitRate < 0.1)
    }

    @Test fun healthySessionPassesCacheCheck() {
        val ledger = CostLedger(fixed)
        ledger.record("s", Usage(0, 10_000, 200))
        ledger.record("s", Usage(10_000, 400, 200))
        ledger.record("s", Usage(10_400, 300, 200))
        assertEquals(listOf(BudgetVerdict.Ok), BudgetGuard(ledger, limitUsd = 10.0).check("s"))
    }

    @Test fun builtInPricesFollowThePublishedTable() {
        val peak = Instant.parse("2026-11-25T07:00:00Z") // Wednesday 07:00 UTC
        val offPeak = Instant.parse("2026-11-25T12:00:00Z")
        val weekend = Instant.parse("2026-11-28T07:00:00Z") // Saturday
        assertEquals(0.3, DeepSeekPricing.price("deepseek-flash", peak).inputCacheMissPerMillion, 1e-12)
        assertEquals(0.15, DeepSeekPricing.price("deepseek-flash", offPeak).inputCacheMissPerMillion, 1e-12)
        assertEquals(0.003, DeepSeekPricing.price("deepseek-flash", weekend).inputCacheHitPerMillion, 1e-12)
        assertEquals(3.96, DeepSeekPricing.price("deepseek-v4-pro", peak).outputPerMillion, 1e-12)
        assertEquals(0.3, DeepSeekPricing.price("deepseek-v4-flash", peak).inputCacheMissPerMillion, 1e-12)
        // Unknown model: charged as the most expensive known one, never under-counted.
        assertEquals(1.32, DeepSeekPricing.price("something-new", peak).inputCacheMissPerMillion, 1e-12)
    }

    @Test fun peakHourBoundaries() {
        fun at(h: Int, m: Int = 0) = Instant.parse("2026-11-25T%02d:%02d:00Z".format(h, m))
        assertEquals(listOf(false, true, true, false, false, true, true, false), listOf(0, 1, 3, 4, 5, 6, 9, 10).map { DeepSeekPricing.isPeak(at(it)) })
        assertTrue(DeepSeekPricing.isPeak(at(3, 59)))
    }

    @Test fun ledgerPricesEachRequestAtItsOwnTime() {
        val ledger = CostLedger()
        ledger.record("s", Usage(0, 1_000_000, 0), "deepseek-flash", Instant.parse("2026-11-25T07:00:00Z"))
        ledger.record("s", Usage(0, 1_000_000, 0), "deepseek-flash", Instant.parse("2026-11-25T12:00:00Z"))
        assertEquals(0.3 + 0.15, ledger.totalCostUsd(), 1e-9)
    }

    @Test fun sameRequestIdIsRecordedOnce() {
        val ledger = CostLedger(fixed)
        ledger.record("s", Usage(100, 10, 5), "m", requestId = "r1")
        ledger.record("s", Usage(100, 10, 5), "m", requestId = "r1")
        ledger.record("s", Usage(100, 10, 5), "m", requestId = "r2")
        assertEquals(2, ledger.turns("s").size)
    }
}
