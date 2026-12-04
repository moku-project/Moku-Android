package dev.moku.mobile

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import dev.moku.mobile.core.CrashReports
import java.lang.reflect.Method

class MokuApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Before anything else, so crashes in background downloads are caught too, not just the UI's.
        CrashReports.install(this)
    }

    // Backgrounded or short on memory: the core empties its page and video caches so Android is less likely to kill Moku.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
        val trim = coreTrimMemory ?: return
        Thread({ runCatching { trim.invoke(null) }.onFailure { Log.w(TAG, "core TrimMemory", it) } }, "core-trim").start()
    }

    private companion object {
        const val TAG = "MokuApplication"

        // Tsunagu added TrimMemory after 0.8.2; looked up by name so this builds and runs against an older AAR too.
        val coreTrimMemory: Method? by lazy {
            runCatching { Class.forName("dev.moku.tsunagu.embedded.Embedded").getMethod("trimMemory") }.getOrNull()
        }
    }
}
