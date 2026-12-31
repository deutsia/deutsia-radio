package com.opensource.i2pradio.net

import okhttp3.Call
import okhttp3.EventListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The calls of the clients that have this as their listener, until the last byte of each. OkHttp's
 * own list forgets a call as soon as the answer begins, and its pool only closes idle connections.
 */
internal class OpenCalls : EventListener() {
    private val calls = ConcurrentHashMap.newKeySet<Call>()

    override fun callStart(call: Call) { calls += call }
    override fun callEnd(call: Call) { calls -= call }
    override fun callFailed(call: Call, ioe: IOException) { calls -= call }

    fun cancelAll() = calls.forEach(Call::cancel)
}
