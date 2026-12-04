package dev.moku.mobile.core

import android.content.Context
import android.content.Intent
import android.os.Build
import dev.moku.mobile.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

/** Why the core isn't answering; thrown instead of starting it again while a recent attempt has just failed. */
class CoreUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Whether the phone's Tsunagu started. A start that failed is retried at most every [backoffMs], not on every call. */
object CoreHealth {
    sealed interface State {
        data object Starting : State
        data object Ready : State
        data class Failed(val message: String, val attempts: Int, val at: Long) : State
    }

    private val _state = MutableStateFlow<State>(State.Starting)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Waits after the nth failed start: 5 s, 15 s, 1 min, then 5 min. */
    fun backoffMs(attempts: Int): Long = when {
        attempts <= 1 -> 5_000L
        attempts == 2 -> 15_000L
        attempts == 3 -> 60_000L
        else -> 300_000L
    }

    /** Throws while the last failure is recent, so callers fail fast instead of each starting the core again. */
    internal fun checkMayStart(now: Long = System.currentTimeMillis()) {
        val s = _state.value as? State.Failed ?: return
        if (now - s.at < backoffMs(s.attempts)) throw CoreUnavailableException("Moku's library service didn't start: ${s.message}")
    }

    internal fun started() {
        _state.value = State.Ready
    }

    internal fun stopped() {
        if (_state.value == State.Ready) _state.value = State.Starting
    }

    internal fun failed(e: Throwable, now: Long = System.currentTimeMillis()) {
        val attempts = ((_state.value as? State.Failed)?.attempts ?: 0) + 1
        _state.value = State.Failed(e.message ?: e.javaClass.simpleName, attempts, now)
    }

    /** Clears the wait so the next call tries a start right away, for the banner's Retry. */
    fun allowRetry() {
        (_state.value as? State.Failed)?.let { _state.value = it.copy(at = 0L) }
    }

    /** Shares the failure and the end of the core's log as text. */
    fun shareLog(context: Context) {
        val failure = (_state.value as? State.Failed)?.message ?: "none"
        val log = File(context.filesDir, "tsunagu/tsunagu.log").takeIf { it.isFile }?.let { f ->
            runCatching {
                f.inputStream().use { input ->
                    val skip = (f.length() - 48_000).coerceAtLeast(0)
                    input.skip(skip)
                    input.readBytes().toString(Charsets.UTF_8)
                }
            }.getOrNull()
        } ?: "(no core log)"
        val text = buildString {
            appendLine("Moku ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Library service failure: $failure")
            appendLine()
            append(log)
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Moku ${BuildConfig.VERSION_NAME} library service log")
            .putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, "Share log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
