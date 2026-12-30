package dev.moku.mobile.ui.components

import android.util.Log
import kotlinx.coroutines.CancellationException

/** [block]'s answer or its failure, logged under [tag], for a screen that shows the failure; cancelling still cancels. */
suspend fun <T> attempt(tag: String, block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Log.w(tag, "query failed", t)
    Result.failure(t)
}
