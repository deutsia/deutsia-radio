package com.opensource.i2pradio.ui

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A SOCKS5 proxy that leads every name to one local server. Port 9050 is where the app looks for Tor. */
class FakeSocks(port: Int, private val target: Int) : Closeable {
    private val socket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
    }
    val port = socket.localPort
    private val open = CopyOnWriteArrayList<Socket>()

    /** The names that were asked for. */
    val asked = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                open += client
                thread(isDaemon = true) { try { client.use(::serve) } catch (_: IOException) {} }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = DataInputStream(client.getInputStream())
        // A look at the port alone ends here.
        input.readByte()
        repeat(input.readUnsignedByte()) { input.readByte() }
        client.getOutputStream().write(byteArrayOf(5, 0))
        input.skipBytes(3)
        val host = when (input.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress!!
            3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully))
            else -> return
        }
        input.readUnsignedShort()
        asked += host
        Socket("127.0.0.1", target).use { server ->
            open += server
            client.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
            thread(isDaemon = true) { try { client.getInputStream().copyTo(server.getOutputStream()) } catch (_: IOException) {} }
            server.getInputStream().copyTo(client.getOutputStream())
        }
    }

    /** Also hangs up on everybody, like a Tor that dies. */
    override fun close() {
        socket.close()
        open.forEach { try { it.close() } catch (_: IOException) {} }
    }
}
