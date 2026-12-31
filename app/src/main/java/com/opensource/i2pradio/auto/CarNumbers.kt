package com.opensource.i2pradio.auto

import android.content.Context
import com.opensource.i2pradio.utils.LibraryLock
import java.security.SecureRandom

/**
 * What a car, and every app that may see what plays, gets as the number of a station. The stations that come with the app have the
 * same ids on every phone, so with an encrypted library these are others, and only this process knows them.
 */
internal object CarNumbers {
    private const val FIRST = 1L shl 40
    private const val END = 1L shl 62
    private val numbers = HashMap<Long, Long>()

    @Synchronized
    fun of(context: Context, stationId: Long): Long =
        if (!LibraryLock.isEncrypted(context)) stationId
        else numbers.getOrPut(stationId) { FIRST + (SecureRandom().nextLong() and Long.MAX_VALUE) % (END - FIRST) }

    @Synchronized
    fun stationOf(number: Long): Long? = if (number < FIRST) number else numbers.entries.find { it.value == number }?.key
}
