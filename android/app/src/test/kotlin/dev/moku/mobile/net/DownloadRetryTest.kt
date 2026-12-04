package dev.moku.mobile.net

import dev.moku.mobile.library.DownloadRetry
import dev.moku.mobile.library.NoVideoException
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class DownloadRetryTest {
    @Test
    fun connectionTroubleIsRetried() {
        assertTrue(DownloadRetry.shouldRetry(SocketTimeoutException("read timed out"), 0))
        assertTrue(DownloadRetry.shouldRetry(IOException("unexpected end of stream"), 3))
        assertTrue(DownloadRetry.shouldRetry(HttpException(503), 0))
        assertTrue(DownloadRetry.shouldRetry(RuntimeException("wrapped", IOException("reset")), 0))
    }

    @Test
    fun retriesStopAtTheLimit() {
        assertFalse(DownloadRetry.shouldRetry(IOException("x"), DownloadRetry.MAX_ATTEMPTS - 1))
    }

    @Test
    fun permanentFailuresFailAtOnce() {
        assertFalse(DownloadRetry.shouldRetry(PermanentHttpException(404, "gone"), 0))
        assertFalse(DownloadRetry.shouldRetry(HttpException(404), 0))
        assertFalse(DownloadRetry.shouldRetry(CloudflareChallengeException("example.org"), 0))
        assertFalse(DownloadRetry.shouldRetry(NoVideoException(), 0))
        assertFalse(DownloadRetry.shouldRetry(IOException("outer", PermanentHttpException(410, "gone")), 0))
    }

    @Test
    fun otherErrorsAreNotRetried() {
        assertFalse(DownloadRetry.shouldRetry(IllegalStateException("parse failed"), 0))
        assertFalse(DownloadRetry.shouldRetry(null, 0))
    }
}
