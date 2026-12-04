package dev.moku.mobile.ui.extensions

import dev.moku.mobile.extension.ExtensionSignerChangedException
import dev.moku.mobile.ui.components.MokuToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Shows why an install failed. A new signing key is the one failure the user can overrule, and only by tapping
 * the toast's action, which runs [installAnyway].
 */
internal fun showInstallFailure(scope: CoroutineScope, error: Throwable, fallback: String, installAnyway: suspend () -> Unit) {
    if (error is ExtensionSignerChangedException) {
        MokuToast.show(
            "${error.packageName.substringAfterLast('.')} has a new signing key. Install only if you trust it.",
            action = "Install anyway",
            onAction = { scope.launch { installAnyway() } },
        )
    } else {
        MokuToast.show(error.message ?: fallback, long = true)
    }
}
