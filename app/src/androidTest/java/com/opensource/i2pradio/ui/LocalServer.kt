package com.opensource.i2pradio.ui

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A web server on this device that counts who comes. [answer] writes everything after the request. */
class LocalServer(private val page: (String) -> ByteArray? = { null }, port: Int = 0, private val answer: (Socket) -> Unit) : Closeable {
    private val socket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
    }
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
        fun radio(port: Int = 0, page: (String) -> ByteArray? = { null }) = LocalServer(page, port) {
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
            repeat(seconds * 44_100 / 1152) { out.write(SILENT_MP3) }
        }

        /** [seconds] of silence as MP3, after which it sends nothing more and waits until the app hangs up. */
        fun mutedRadio(seconds: Int, onEnd: () -> Unit) = LocalServer {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".toByteArray())
            repeat(seconds * 44_100 / 1152) { out.write(SILENT_MP3) }
            try {
                it.getInputStream().read()
            } finally {
                onEnd()
            }
        }

        /** [seconds] of silence as an MP3 file whose length is known. */
        fun file(seconds: Int) = ByteArrayOutputStream().let { out ->
            repeat(seconds * 44_100 / 1152) { out.write(SILENT_MP3) }
            bytes("audio/mpeg", out.toByteArray())
        }

        /** Silent MP3 without an end that says once what plays, as "Artist - Song". */
        fun radioWithSong(song: String) = LocalServer {
            val every = 8 * SILENT_MP3.size
            val words = "StreamTitle='$song';".toByteArray()
            val block = byteArrayOf(((words.size + 15) / 16).toByte()) + words.copyOf((words.size + 15) / 16 * 16)
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nicy-metaint: $every\r\nConnection: close\r\n\r\n".toByteArray())
            var said = false
            while (true) {
                repeat(8) { _ -> out.write(SILENT_MP3) }
                out.write(if (said) ByteArray(1) else block)
                said = true
                Thread.sleep(150)
            }
        }

        /** Silent MP3 without an end that says [words] about itself: in its answer, and each again as a song and in a tag. */
        fun radioWithWords(words: Map<String, String>) = LocalServer {
            val frames = listOf("TIT2", "TPE1", "TALB", "TRSN", "TCON").fold(ByteArray(0)) { all, id ->
                val body = byteArrayOf(3) + words.values.joinToString(" ").toByteArray()
                all + id.toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + ByteArray(2) + body
            }
            val length = ByteArray(4) { i -> (frames.size shr (7 * (3 - i)) and 0x7F).toByte() }
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n${words.entries.joinToString("") { (key, value) -> "$key: $value\r\n" }}Connection: close\r\n\r\n".toByteArray())
            out.write("ID3".toByteArray() + byteArrayOf(3, 0, 0) + length + frames)
            while (true) {
                repeat(20) { _ -> out.write(SILENT_MP3) }
                Thread.sleep(400)
            }
        }

        /** Silent MP3 without an end that begins with an ID3 tag: a title and a picture of one colour. */
        fun radioWithPicture(color: Int, width: Int = 300, height: Int = 300) = LocalServer {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            val png = ByteArrayOutputStream().also { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }.toByteArray()
            fun frame(id: String, body: ByteArray) =
                id.toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + ByteArray(2) + body
            val frames = frame("TIT2", byteArrayOf(3) + "Blue".toByteArray()) +
                frame("APIC", byteArrayOf(3) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + png)
            // The length of the tag has seven bits in each byte.
            val length = ByteArray(4) { i -> (frames.size shr (7 * (3 - i)) and 0x7F).toByte() }
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".toByteArray())
            out.write("ID3".toByteArray() + byteArrayOf(3, 0, 0) + length + frames)
            while (true) {
                // A bit more than it plays in that time.
                repeat(20) { _ -> out.write(SILENT_MP3) }
                Thread.sleep(400)
            }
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

        /** One frame, 128 kbit/s at 44100 Hz. Zeros after the header are silent. */
        private val SILENT_MP3 = ByteArray(417).also { byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0).copyInto(it) }

        /** 8000 samples of 16 bits a second, one channel, and a length that is never reached. */
        private val WAV: ByteArray = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(Int.MAX_VALUE).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(Int.MAX_VALUE - 36).array()
    }
}
