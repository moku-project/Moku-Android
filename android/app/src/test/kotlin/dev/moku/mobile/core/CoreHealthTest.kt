package dev.moku.mobile.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class CoreHealthTest {
    @Before
    fun reset() {
        CoreHealth.started()
    }

    @Test
    fun backoffGrowsThenCaps() {
        assertEquals(5_000L, CoreHealth.backoffMs(1))
        assertEquals(15_000L, CoreHealth.backoffMs(2))
        assertEquals(60_000L, CoreHealth.backoffMs(3))
        assertEquals(300_000L, CoreHealth.backoffMs(4))
        assertEquals(300_000L, CoreHealth.backoffMs(40))
    }

    @Test
    fun readyAllowsStart() {
        CoreHealth.checkMayStart(now = 0L)
    }

    @Test
    fun recentFailureFailsFastUntilBackoffPasses() {
        CoreHealth.failed(UnsatisfiedLinkError("no libtsunagu.so"), now = 1_000L)
        try {
            CoreHealth.checkMayStart(now = 2_000L)
            fail("expected CoreUnavailableException")
        } catch (e: CoreUnavailableException) {
            assertTrue(e.message!!.contains("libtsunagu"))
        }
        CoreHealth.checkMayStart(now = 1_000L + 5_000L)
    }

    @Test
    fun attemptsCountUpAndResetOnStart() {
        CoreHealth.failed(RuntimeException("a"), now = 0L)
        CoreHealth.failed(RuntimeException("b"), now = 0L)
        val s = CoreHealth.state.value as CoreHealth.State.Failed
        assertEquals(2, s.attempts)
        assertEquals("b", s.message)
        CoreHealth.started()
        CoreHealth.failed(RuntimeException("c"), now = 0L)
        assertEquals(1, (CoreHealth.state.value as CoreHealth.State.Failed).attempts)
    }

    @Test
    fun retryClearsTheWait() {
        CoreHealth.failed(RuntimeException("x"), now = 10_000L)
        CoreHealth.allowRetry()
        CoreHealth.checkMayStart(now = 10_001L)
    }

    @Test
    fun stopOnlyResetsAReadyCore() {
        CoreHealth.stopped()
        assertEquals(CoreHealth.State.Starting, CoreHealth.state.value)
        CoreHealth.failed(RuntimeException("x"), now = 0L)
        CoreHealth.stopped()
        assertTrue(CoreHealth.state.value is CoreHealth.State.Failed)
    }
}
