package com.anilingo.translator.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileTranslatorAndUpdaterTest {

    @Test
    fun raceStaggered_returnsImmediatelyEvenWhenSlowBlockedPeerHangs() = runBlocking {
        val t0 = System.currentTimeMillis()
        val res = MobileTranslator.raceStaggered(
            primary = listOf(
                {
                    Thread.sleep(60)
                    "芙莉莲，真的很漂亮！"
                },
                {
                    // Simulates blocked Google socket hanging for 8 seconds on China mobile network
                    Thread.sleep(8000)
                    ""
                }
            ),
            hedge = listOf({ "backup" }),
            hedgeDelayMs = 400L,
            timeoutMs = 5000L,
        )
        val elapsed = System.currentTimeMillis() - t0
        assertEquals("芙莉莲，真的很漂亮！", res)
        assertTrue("Expected non-blocking return < 800ms, got ${elapsed}ms", elapsed < 800L)
    }

    @Test
    fun raceStaggered_launchesHedgeImmediatelyWhenAllPrimariesFailFast() = runBlocking {
        val t0 = System.currentTimeMillis()
        val res = MobileTranslator.raceStaggered(
            primary = listOf({ "" }, { throw RuntimeException("network blocked") }),
            hedge = listOf({ "备用线路成功" }),
            hedgeDelayMs = 2000L,
            timeoutMs = 5000L,
        )
        val elapsed = System.currentTimeMillis() - t0
        assertEquals("备用线路成功", res)
        assertTrue("Expected immediate hedge < 500ms, got ${elapsed}ms", elapsed < 500L)
    }

    @Test
    fun mobileUpdater_semverComparisonWorksAcrossDoubleDigits() {
        assertTrue(MobileUpdater.isNewer("v1.10.0", "1.9.9"))
        assertTrue(MobileUpdater.isNewer("1.5.1", "1.5.0"))
        assertFalse(MobileUpdater.isNewer("v1.5.1", "1.5.1"))
        assertFalse(MobileUpdater.isNewer("1.4.2", "1.5.1"))
    }
}
