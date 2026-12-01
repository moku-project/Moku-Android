package dev.moku.mobile.core

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Restores replace what singletons and caches already loaded, and the core's token changes with it; a fresh
// process is the only state everything agrees on.
object AppRestart {
    /** Restarts the phone's Tsunagu, which applies a staged restore, then relaunches the app in a new process. */
    suspend fun restart(context: Context) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            TsunaguCore.stop()
            // Starting here, not in the next process, means the restore is applied before the process goes away.
            runCatching { TsunaguCore.start(app) }.onFailure { Log.w(TAG, "restarting the core", it) }
            TsunaguCore.stop()
        }
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)?.component
        if (launch != null) app.startActivity(Intent.makeRestartActivityTask(launch))
        Runtime.getRuntime().exit(0)
    }

    private const val TAG = "AppRestart"
}
