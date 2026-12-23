package com.opensource.i2pradio.ui

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A web server on this device that counts who comes. [answer] writes everything after the request. */
class LocalServer(private val page: (String) -> ByteArray? = { null }, private val answer: (Socket) -> Unit) : Closeable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val visits = AtomicInteger()

    /** What was asked for. */
    val paths = CopyOnWriteArrayList<String>()
    val url = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                visits.incrementAndGet()
                thread(isDaemon = true) {
                    try {
                        client.use {
                            val lines = it.getInputStream().bufferedReader()
                            val path = lines.readLine().orEmpty().split(' ').getOrElse(1) { "" }
                            while (!lines.readLine().isNullOrEmpty()) Unit
                            paths += path
                            val body = page(path)
                            if (body == null) answer(it)
                            else it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                        }
                    } catch (_: IOException) {
                        // The app hung up.
                    }
                }
            }
        }
    }

    override fun close() = socket.close()

    companion object {
        fun bytes(type: String, body: ByteArray) = LocalServer {
            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
        }

        /** Silence without an end, as a WAV file. */
        fun radio(page: (String) -> ByteArray? = { null }) = LocalServer(page) {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(WAV)
            val second = ByteArray(16_000)
            while (true) {
                out.write(second)
                Thread.sleep(200)
            }
        }

        /** The same, but it hangs up after [seconds], although the file claims to be much longer. */
        fun shortWav(seconds: Int) = LocalServer {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(WAV)
            out.write(ByteArray(seconds * 16_000))
        }

        /** [seconds] of silence as MP3, after which the station hangs up. */
        fun shortRadio(seconds: Int) = LocalServer {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".toByteArray())
            // 128 kbit/s at 44100 Hz. A frame of zeros after the header is silent.
            val frame = ByteArray(417)
            byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0).copyInto(frame)
            repeat(seconds * 44_100 / 1152) { out.write(frame) }
        }

        /** An MP3 station that hangs up on the first listener and lets nobody in until [open]. */
        fun droppingRadio(open: () -> Boolean): LocalServer {
            val listeners = AtomicInteger()
            return LocalServer {
                val out = it.getOutputStream()
                val first = listeners.getAndIncrement() == 0
                if (!first && !open()) {
                    out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return@LocalServer
                }
                out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".toByteArray())
                // The recorder does not look into it.
                repeat(if (first) 5 else Int.MAX_VALUE) {
                    out.write(ByteArray(2_000))
                    Thread.sleep(200)
                }
            }
        }

        fun status(code: Int) = LocalServer {
            it.getOutputStream().write("HTTP/1.1 $code No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }

        /** 8000 samples of 16 bits a second, one channel, and a length that is never reached. */
        private val WAV: ByteArray = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(Int.MAX_VALUE).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(Int.MAX_VALUE - 36).array()
    }
}
