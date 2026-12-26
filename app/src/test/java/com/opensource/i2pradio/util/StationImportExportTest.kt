package com.opensource.i2pradio.util

import android.content.Context
import android.net.Uri
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayOutputStream

class StationImportExportTest {

    private val context = mockk<Context>()

    private val own = RadioStation(
        name = "Own, proxy", streamUrl = "http://radio.example/a", genre = "Jazz",
        useProxy = true, proxyType = "CUSTOM", proxyHost = "proxy.example", proxyPort = 1080,
        customProxyProtocol = "SOCKS5", proxyAuthType = "DIGEST", proxyConnectionTimeout = 45,
        proxyUsername = "someuser", proxyPassword = "somesecret"
    )
    private val direct = RadioStation(name = "Direct", streamUrl = "http://radio.example/b", genre = "Jazz")
    private val tor = RadioStation(
        name = "Hidden", streamUrl = "http://abc.onion/c", genre = "Jazz",
        useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9050
    )

    private fun export(format: FileFormat, vararg stations: RadioStation): String {
        val out = ByteArrayOutputStream()
        val list = stations.toList()
        when (format) {
            FileFormat.CSV -> StationImportExport.exportToCsv(context, list, out)
            FileFormat.JSON -> StationImportExport.exportToJson(context, list, out)
            FileFormat.M3U -> StationImportExport.exportToM3u(context, list, out)
            FileFormat.PLS -> StationImportExport.exportToPls(context, list, out)
        }
        return out.toString("UTF-8")
    }

    private fun import(content: String): List<RadioStation> {
        val uri = mockk<Uri>()
        every { uri.toString() } returns "content://documents/1"
        every { context.contentResolver.openInputStream(uri) } returns content.byteInputStream()
        val result = StationImportExport.importFromUri(context, uri)
        assertEquals(emptyList<String>(), result.errors)
        return result.stations
    }

    private fun RadioStation.connection() = listOf(
        name, streamUrl, useProxy, proxyType, customProxyProtocol, proxyAuthType, proxyConnectionTimeout
    )

    @Test
    fun `a custom proxy comes back as it was, without its login`() {
        for (format in FileFormat.entries) {
            val file = export(format, own, direct, tor)
            assertFalse("$format", file.contains("someuser") || file.contains("somesecret"))
            val back = import(file)
            assertEquals("$format", listOf(own, direct, tor).map { it.connection() }, back.map { it.connection() })
            assertEquals("$format", "proxy.example" to 1080, back[0].proxyHost to back[0].proxyPort)
            assertEquals("$format", "" to "", back[0].proxyUsername to back[0].proxyPassword)
        }
    }

    @Test
    fun `an old translated login type is exported by its stable name`() {
        for (format in FileFormat.entries) {
            assertEquals("$format", "DIGEST", import(export(format, own.copy(proxyAuthType = "ÖZET")))[0].proxyAuthType)
        }
    }

    @Test
    fun `files of older versions can still be read`() {
        val files = listOf(
            "name,url,proxyType,proxyHost,proxyPort,genre,coverArtUri,isLiked\n" +
                "A,http://radio.example/a,CUSTOM,proxy.example,8080,Jazz,,true\n",
            """{"version":1,"app":"deutsia radio","stations":[{"name":"A","streamUrl":"http://radio.example/a",
                "proxyType":"CUSTOM","proxyHost":"proxy.example","proxyPort":8080,"genre":"Jazz","coverArtUri":null,"isLiked":true}]}""",
            "#EXTM3U\n#EXTINF:-1,A [Custom]\n#I2PRADIO:genre=Jazz\n#I2PRADIO:proxyType=CUSTOM\n" +
                "#I2PRADIO:proxyHost=proxy.example\n#I2PRADIO:proxyPort=8080\n#I2PRADIO:liked=true\nhttp://radio.example/a\n",
            "[playlist]\nNumberOfEntries=1\nFile1=http://radio.example/a\nTitle1=A [Custom]\nLength1=-1\n" +
                "; I2PRADIO:genre=Jazz\n; I2PRADIO:proxyType=CUSTOM\n; I2PRADIO:proxyHost=proxy.example\n" +
                "; I2PRADIO:proxyPort=8080\n; I2PRADIO:liked=true\nVersion=2\n"
        )
        for (file in files) {
            val station = import(file).single()
            assertEquals(
                file, listOf("A", "http://radio.example/a", true, "CUSTOM", "HTTP", "NONE", 30), station.connection()
            )
            assertEquals(file, listOf("proxy.example", 8080, "Jazz", true),
                station.run { listOf(proxyHost, proxyPort, genre, isLiked) })
        }
    }

    @Test
    fun `a mark at the start, big letters and a name like onion change nothing`() {
        assertEquals(listOf("A"), import("\uFEFFname,url\nA,http://radio.example/a\n").map { it.name })
        val list = import("#EXTM3U\n#EXTINF:-1,B\nHTTP://www.onionradio.example/live.i2p.mp3\n#EXTINF:-1,C\nhttp://abc.onion/c\n#EXTINF:-1,D\nhttp://abc.i2p/d\n")
        assertEquals(listOf("NONE", "TOR", "I2P"), list.map { it.proxyType })
    }

    @Test
    fun `nonsense in a file gives the defaults`() {
        val back = import(
            "name,url,proxyType,proxyHost,proxyPort,customProxyProtocol,proxyAuthType,proxyConnectionTimeout\n" +
                "A,http://radio.example/a,CUSTOM,proxy.example,8080,GOPHER,NTLM,99999999999\n"
        ).single()
        assertEquals(listOf("HTTP", "NONE", 30), back.run { listOf(customProxyProtocol, proxyAuthType, proxyConnectionTimeout) })
    }
}
