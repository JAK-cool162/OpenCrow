package dev.opencrow.cost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CostTest {
    // Round example numbers for the tests, not real provider prices.
    private val prices = PriceTable(inputCacheHitPerMillion = 0.1, inputCacheMissPerMillion = 1.0, outputPerMillion = 2.0)

    @Test fun pricesHitsAndMissesSeparately() {
        val cost = prices.costUsd(Usage(cacheHitTokens = 1_000_000, cacheMissTokens = 1_000_000, outputTokens = 500_000))
        assertEquals(0.1 + 1.0 + 1.0, cost, 1e-9)
    }

    @Test fun ledgerShowsSavingsFromCache() {
        val ledger = CostLedger(prices)
        ledger.record("s", Usage(0, 40_000, 500))
        ledger.record("s", Usage(40_000, 1_000, 500))
        assertTrue(ledger.uncachedCostUsd() > ledger.totalCostUsd())
        assertEquals(1, ledger.turns("s").last().turnIndex)
    }

    @Test fun stopsAtLimit() {
        val ledger = CostLedger(prices)
        val guard = BudgetGuard(ledger, limitUsd = 0.05)
        ledger.record("s", Usage(0, 60_000, 0)) // $0.06
        assertFalse(guard.mayProceed("s"))
        assertTrue(guard.check("s").first() is BudgetVerdict.Stop)
    }

    @Test fun warnsBeforeLimit() {
        val ledger = CostLedger(prices)
        val guard = BudgetGuard(ledger, limitUsd = 1.0, warnFraction = 0.5)
        ledger.record("s", Usage(0, 600_000, 0)) // $0.60
        assertTrue(guard.check("s").any { it is BudgetVerdict.Warn })
        assertTrue(guard.mayProceed("s"))
    }

    @Test fun firstTurnMissIsNotACacheFailure() {
        val ledger = CostLedger(prices)
        ledger.record("s", Usage(0, 40_000, 100))
        assertEquals(listOf(BudgetVerdict.Ok), BudgetGuard(ledger, limitUsd = 10.0).check("s"))
    }

    @Test fun detectsHistoryReplayPattern() {
        // Every turn re-sends a growing, uncached prompt: the pattern that costs ~14x.
        val ledger = CostLedger(prices)
        ledger.record("s", Usage(0, 10_000, 200))
        ledger.record("s", Usage(500, 20_000, 200))
        ledger.record("s", Usage(500, 30_000, 200))
        val broken = BudgetGuard(ledger, limitUsd = 10.0).check("s").filterIsInstance<BudgetVerdict.CacheBroken>()
        assertEquals(1, broken.size)
        assertTrue(broken[0].hitRate < 0.1)
    }

    @Test fun healthySessionPassesCacheCheck() {
        val ledger = CostLedger(prices)
        ledger.record("s", Usage(0, 10_000, 200))
        ledger.record("s", Usage(10_000, 400, 200))
        ledger.record("s", Usage(10_400, 300, 200))
        assertEquals(listOf(BudgetVerdict.Ok), BudgetGuard(ledger, limitUsd = 10.0).check("s"))
    }
}
