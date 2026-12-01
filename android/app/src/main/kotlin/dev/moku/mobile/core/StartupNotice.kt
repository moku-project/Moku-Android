package dev.moku.mobile.core

import android.content.Context
import androidx.core.content.edit

/** A message saved for the next launch, for things that happen while the app can't show them or right before it restarts. */
object StartupNotice {
    private const val PREFS = "startup_notice"
    private const val KEY = "message"

    fun post(context: Context, message: String) {
        // commit, not apply: the process may exit right after this.
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { putString(KEY, message) }
    }

    /** The saved message, once. */
    fun take(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val message = prefs.getString(KEY, null) ?: return null
        prefs.edit(commit = true) { remove(KEY) }
        return message
    }
}
