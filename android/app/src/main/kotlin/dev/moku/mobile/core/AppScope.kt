package dev.moku.mobile.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * For writes that must finish even when the screen that started them closes, like progress saved on leaving the
 * reader or a long series marked read. A screen's own scope is cancelled as it goes away.
 */
object AppScope : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.IO)
