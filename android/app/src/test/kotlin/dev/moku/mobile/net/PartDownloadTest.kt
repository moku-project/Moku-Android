package dev.moku.mobile.net

import dev.moku.mobile.net.PartDownload.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PartDownloadTest {
    @Test
    fun freshDownloadAlwaysStartsOver() {
        assertEquals(Mode.RESTART, PartDownload.modeFor(200, null, 0))
        assertEquals(Mode.RESTART, PartDownload.modeFor(206, "bytes 0-99/100", 0))
    }

    @Test
    fun appendsOnlyWhenTheRangeStartsAtThePart() {
        assertEquals(Mode.APPEND, PartDownload.modeFor(206, "bytes 500-999/1000", 500))
        assertEquals(Mode.RESTART, PartDownload.modeFor(206, "bytes 0-999/1000", 500))
        assertEquals(Mode.RESTART, PartDownload.modeFor(206, null, 500))
    }

    @Test
    fun serverIgnoringRangeRestarts() {
        assertEquals(Mode.RESTART, PartDownload.modeFor(200, null, 500))
    }

    @Test
    fun rangePastTheEndOfAFinishedPartIsDone() {
        assertEquals(Mode.ALREADY_DONE, PartDownload.modeFor(416, "bytes */1000", 1000))
        assertEquals(Mode.RESTART, PartDownload.modeFor(416, "bytes */900", 1000))
    }

    @Test
    fun clientErrorsArePermanentExceptTimeoutsAndRateLimits() {
        assertTrue(httpFailure(404, "x") is PermanentHttpException)
        assertTrue(httpFailure(403, "x") is PermanentHttpException)
        assertFalse(httpFailure(408, "x") is PermanentHttpException)
        assertFalse(httpFailure(429, "x") is PermanentHttpException)
        assertFalse(httpFailure(503, "x") is PermanentHttpException)
    }
}
