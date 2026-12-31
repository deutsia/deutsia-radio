package com.opensource.i2pradio.util

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * For work that must be finished once it has begun, such as writing to the library.
 * A screen's own scope ends when the device is rotated. Whoever launches here checks
 * that its screen still exists before touching it.
 */
val appScope = CoroutineScope(
    SupervisorJob() + Dispatchers.Default +
        // An encrypted library is closed when the app is left, which must not crash it.
        CoroutineExceptionHandler { _, e -> Log.e("AppScope", "Background work failed: ${e.javaClass.simpleName}") }
)
