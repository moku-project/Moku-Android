package dev.moku.mobile.library

import dev.moku.mobile.backend.LocalBackendFactory
import dev.moku.mobile.net.PermanentHttpException
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeException
import java.io.IOException
import java.util.concurrent.TimeoutException

/** Which download failures are worth another try: dropped connections and timeouts, a few times, and nothing else. */
internal object DownloadRetry {
    /** Runs in all, the first included. With WorkManager's 30 s linear backoff the last one starts ~5 min in. */
    const val MAX_ATTEMPTS = 5

    /** Each server wait is up to 8 min, so this gives a server download over an hour. */
    const val MAX_SERVER_WAITS = 10

    fun shouldRetry(failure: Throwable?, runAttemptCount: Int): Boolean =
        failure != null && runAttemptCount + 1 < MAX_ATTEMPTS && isTransient(failure)

    fun isTransient(failure: Throwable): Boolean {
        val chain = generateSequence(failure) { it.cause.takeIf { c -> c !== it } }.take(8).toList()
        if (chain.any(::isPermanent)) return false
        return chain.any { it is IOException || it is TimeoutException || (it is HttpException && retryableStatus(it.code)) }
    }

    private fun isPermanent(t: Throwable): Boolean =
        t is PermanentHttpException || t is CloudflareChallengeException || t is NoVideoException ||
            t is LocalBackendFactory.UnresolvableOriginException || (t is HttpException && !retryableStatus(t.code))

    private fun retryableStatus(code: Int) = code >= 500 || code == 408 || code == 429
}
