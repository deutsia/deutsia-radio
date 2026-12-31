package com.opensource.i2pradio.recording

/** Gives out the streams of the test by their path. */
class AssetServer(context: android.content.Context) : AutoCloseable {
    /** The paths that somebody wanted. */
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"

    init {
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread(isDaemon = true) {
                    runCatching {
                        client.use {
                            val lines = it.getInputStream().bufferedReader()
                            val path = lines.readLine().split(' ')[1]
                            while (!lines.readLine().isNullOrEmpty()) Unit
                            asked += path
                            val body = runCatching { context.assets.open("streams$path").use { file -> file.readBytes() } }.getOrNull()
                            val type = TYPES[path.substringAfterLast('.')] ?: "application/octet-stream"
                            it.getOutputStream().write(
                                if (body == null) "HTTP/1.1 404 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                                else "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body
                            )
                        }
                    }
                }
            }
        }
    }

    override fun close() = server.close()

    private companion object {
        val TYPES = mapOf(
            "mp3" to "audio/mpeg", "aac" to "audio/aac", "ogg" to "audio/ogg", "ts" to "video/mp2t", "m3u8" to "application/vnd.apple.mpegurl", "mpd" to "application/dash+xml"
        )
    }
}
