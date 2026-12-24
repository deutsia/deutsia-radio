package com.opensource.i2pradio.ui.parts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** The wall clock, looked at again [every] so many milliseconds while the screen is shown. */
@Composable
internal fun wallClock(every: Long?): Long {
    val owner = LocalLifecycleOwner.current
    val now by produceState(System.currentTimeMillis(), every, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(every ?: break)
            }
        }
    }
    return now
}
