package com.opensource.i2pradio.util

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.util.Base64
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream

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

    private fun read(input: InputStream, name: String? = null): StationImportExport.ImportResult {
        val uri = mockk<Uri>()
        every { uri.toString() } returns "content://documents/1"
        val cursor = mockk<Cursor>(relaxed = true)
        every { cursor.moveToFirst() } returns true
        every { cursor.getString(0) } returns name
        every { context.contentResolver.query(uri, any(), null, null, null) } returns cursor
        every { context.contentResolver.openInputStream(uri) } returns input
        return StationImportExport.importFromUri(context, uri)
    }

    private fun import(content: String, name: String? = null): List<RadioStation> {
        val result = read(content.byteInputStream(), name)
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

    @Test
    fun `a csv without a header or with semicolons is read`() {
        val expected = listOf("Radio X" to "http://radio.example/a", "Pop, Rock" to "http://radio.example:8000/;")
        val files = listOf(
            "Radio X,http://radio.example/a\n\"Pop, Rock\",http://radio.example:8000/;\n",
            "http://radio.example/a,Radio X\nhttp://radio.example:8000/;,\"Pop, Rock\"\n",
            "Radio X;http://radio.example/a\nPop, Rock;\"http://radio.example:8000/;\"\n",
            "name;url\nRadio X;http://radio.example/a\nPop, Rock;\"http://radio.example:8000/;\"\n"
        )
        for (file in files) assertEquals(file, expected, import(file, "stations.csv").map { it.name to it.streamUrl })
        assertEquals(expected, import(files.last()).map { it.name to it.streamUrl })
    }

    @Test
    fun `a csv keeps its proxies or is not read`() {
        for (file in listOf(
            "name;url;proxyType\nA;http://radio.example/stream;TOR\n",
            "A,http://radio.example/stream,TOR\n", "A;http://radio.example/stream;TOR\n"
        )) assertEquals(file, listOf("TOR"), import(file, "stations.csv").map { it.proxyType })
        assertEquals(listOf("Radio X" to "TOR"), import("http://radio.example/stream;Radio X;TOR\n", "stations.csv").map { it.name to it.proxyType })
        assertEquals(listOf("NONE", "TOR"), import("A,http://radio.example/a,\nB,http://radio.example/b,TOR\n", "stations.csv").map { it.proxyType })
        assertEquals(listOf("NONE", "TOR"), import("Tor,http://radio.example/a,NONE\nB,http://radio.example/b,TOR\n", "stations.csv").map { it.proxyType })
        assertEquals(listOf("TOR"), import("name;url;Weg\nA;http://radio.example/stream;TOR\n", "stations.csv").map { it.proxyType })
        for (file in listOf(
            "Sender,Adresse,Proxy\nA,http://radio.example/stream,TOR\n",
            "Sender;Adresse;Weg\nA;http://radio.example/stream;TOR\n",
            "Sender,Adresse,Weg\nA,http://radio.example/stream,TOR\n",
            "My stations\nA,http://radio.example/stream,TOR\n",
            "A\thttp://radio.example/stream\tTOR\n",
            "http://radio.example/stream\tA\tTOR\n",
            "http://radio.example/stream|A|TOR\n",
            "http://radio.example/stream TOR\n",
            "http://radio.example/stream;Radio X, the best;TOR\n",
            "http://radio.example/stream;Pop,Rock;TOR\n",
            "A,http://radio.example/stream;TOR\n",
            "A,http://radio.example/stream,over Tor\n"
        )) for (name in listOf("stations.csv", "stations.pls", "stations.json", "stations.m3u")) {
            val result = read(file.byteInputStream(), name)
            // An .m3u has an address in every line that starts like one.
            if (name.endsWith("m3u") && file.startsWith("http")) continue
            assertEquals("$name $file", emptyList<RadioStation>(), result.stations)
            if (name.endsWith("csv")) assertEquals(file, listOf("CSV must have 'name' and 'url' columns"), result.errors)
        }
        val mixed = read("A,http://radio.example/a\nB,http://radio.example/b,over Tor\n".byteInputStream(), "stations.csv")
        assertEquals(listOf("A"), mixed.stations.map { it.name })
        assertEquals(1, mixed.errors.size)
    }

    /** Only the address and the type of each station that was read. */
    private fun ways(file: String, name: String) = read(file.byteInputStream(), name).stations.map { it.streamUrl to it.proxyType }

    @Test
    fun `a text or m3u keeps the proxy type beside an address`() {
        val address = "http://radio.example/stream"
        for (type in listOf("TOR", "I2P", "CUSTOM")) {
            for (line in listOf("$address $type", "$address,$type", "$address;$type", "$address\t$type", "$address|A|$type", "$address [$type]", "$address,A,$type,Jazz")) {
                for (name in listOf("stations.txt", "stations.m3u")) assertEquals("$name $line", listOf(address to type), ways("$line\n", name))
            }
            for (line in listOf("A,$address,$type", "A;$address;$type", "A\t$address\t$type", "A | $address | $type", "$type $address", "A - $type - $address", "proxy=$type url=$address")) {
                if (line.startsWith("proxy")) assertEquals(line, emptyList<Any>(), ways("$line\n", "stations.txt"))
                else assertEquals(line, listOf(address to type), ways("$line\n", "stations.txt"))
            }
        }
        val tor = read("$address TOR\n".byteInputStream(), "stations.txt").stations.single()
        assertEquals(listOf(true, "127.0.0.1", 9050), listOf(tor.useProxy, tor.proxyHost, tor.proxyPort))
        assertEquals(listOf("http://radio.example:8000/;stream.mp3" to "TOR"), ways("http://radio.example:8000/;stream.mp3,TOR\n", "stations.txt"))
        assertEquals(listOf(address to "NONE"), ways("Radio X,$address,NONE\n", "stations.txt"))
        assertEquals(listOf("http://abc.onion/stream" to "TOR"), ways("http://abc.onion/stream works over I2P too\n", "stations.txt"))
    }

    @Test
    fun `a text or m3u that may mean a proxy never gives a direct station`() {
        val address = "http://radio.example/stream"
        for (name in listOf("stations.txt", "stations.m3u")) {
            for (line in listOf("$address over Tor", "$address,over Tor", "$address,TOR only", "$address TOR 127.0.0.1", "$address TOR,I2P", "$address via proxy")) {
                val result = read("$line\nhttp://b.example/stream\n".byteInputStream(), name)
                assertEquals("$name $line", listOf("http://b.example/stream"), result.stations.map { it.streamUrl })
                assertEquals("$name $line", listOf("Entry 1: Invalid URL"), result.errors)
            }
        }
        for (text in listOf(
            "Radio over Tor $address", "Radio X (over Tor)\n$address", "Two over Tor\n$address http://b.example/stream", "Tor stations:\n\nA\n$address\n\nB\nhttp://b.example/stream",
            "# only with I2P\n$address", "$address\nTOR", "name: A\nurl: $address\nproxy: TOR"
        )) assertEquals(text, emptyList<Any>(), ways("$text\n", "stations.txt"))
        assertEquals(listOf("TOR", "TOR"), ways("TOR\n$address\n$address\n", "stations.txt").map { it.second })
    }

    @Test
    fun `an entry that is no station is named without words of Java`() {
        val result = read("[null, 5, [], {\"name\": \"A\", \"url\": \"http://a.example/live\"}]".byteInputStream(), "stations.json")
        assertEquals(listOf("A"), result.stations.map { it.name })
        assertEquals(List(3) { "Entry $it: Not a station" }, result.errors)
    }

    @Test
    fun `a proxy named after an address in a text belongs to that one`() {
        val none = "NONE"
        fun block(name: String, proxy: String) = "Name: $name\nURL: http://$name.example/stream\nGenre: Pop\nProxy: $proxy\n"
        val blocks = listOf(block("a", "TOR"), block("b", none), block("c", "TOR"), block("d", none))
        val apart = read(blocks.joinToString("\n").byteInputStream(), "stations.txt")
        assertEquals(listOf("http://b.example/stream" to none, "http://d.example/stream" to none), apart.stations.map { it.streamUrl to it.proxyType })
        assertEquals(listOf("Entry 1: Invalid URL", "Entry 3: Invalid URL"), apart.errors)
        // Without empty lines it is not sure whose proxy it is, so b and d are refused too.
        assertEquals(emptyList<Any>(), ways(blocks.joinToString(""), "stations.txt"))
        assertEquals(
            listOf("http://abc.onion/stream" to "TOR", "http://b.example/stream" to none),
            ways("URL: http://abc.onion/stream\nProxy: TOR\n\n" + block("b", none), "stations.txt")
        )
        // The type first
        assertEquals(
            listOf("http://a.example/stream" to "TOR", "http://b.example/stream" to none, "http://c.example/stream" to "I2P"),
            ways("Proxy: TOR\nURL: http://a.example/stream\n\nProxy: NONE\nURL: http://b.example/stream\n\nProxy: I2P\nURL: http://c.example/stream\n", "stations.txt")
        )
    }

    @Test
    fun `a remark under an address in a text refuses that one and the next`() {
        for (remark in listOf("via Tor", "(over I2P only)", "via Tor\n", "TOR", "TOR\n")) {
            val result = read("http://first.example/stream\n\nhttp://a.example/stream\n$remark\nhttp://b.example/stream\n".byteInputStream(), "stations.txt")
            assertEquals(remark, listOf("http://first.example/stream"), result.stations.map { it.streamUrl })
            assertEquals(remark, listOf("Entry 2: Invalid URL", "Entry 3: Invalid URL"), result.errors)
        }
        // Headings
        for (heading in listOf("Tor:", "TOR:", "# TOR")) {
            val rest = ways("http://a.example/stream\n\n$heading\nhttp://b.example/stream\n", "stations.txt").toMap()
            assertEquals(heading, "NONE", rest["http://a.example/stream"])
            assertEquals(heading, "TOR", rest["http://b.example/stream"])
        }
    }

    @Test
    fun `a named field that sticks to an address is not a part of it`() {
        val address = "http://radio.example/stream"
        for (name in listOf("stations.txt", "stations.m3u")) {
            for (field in listOf(";proxy=TOR", ",type=tor", ";proxytype=TOR", ",Jazz,proxy=tor", "(TOR)", "(proxy=TOR)", "; proxy=TOR")) {
                assertEquals("$name $field", listOf(address to "TOR"), ways("$address$field\n", name))
            }
            assertEquals(name, listOf(address to "NONE"), ways("$address;proxy=NONE\n", name))
            for (field in listOf(";proxy=10.0.0.1:8080", ",proxy=yes")) assertEquals("$name $field", emptyList<Any>(), ways("$address$field\n", name))
            for (whole in listOf("$address;type=mp3", "$address(1)", "$address?type=a,b")) assertEquals(name, listOf(whole to "NONE"), ways("$whole\n", name))
        }
        for (name in listOf("stations.csv", "stations.txt")) assertEquals(name, emptyList<Any>(), ways("A,$address;proxy=TOR\n", name).filter { it.second == "NONE" })
    }

    @Test
    fun `pls and json keep the proxy type beside an address, and names their mark in any letters`() {
        val address = "http://radio.example/stream"
        fun files(line: String) = listOf("[playlist]\nFile1=$line\nTitle1=A\n" to "a.pls", "[\"$line\"]" to "a.json")
        for ((file, name) in files("$address TOR") + files("$address,TOR")) assertEquals(file, listOf(address to "TOR"), ways(file, name))
        for ((file, name) in files("$address over Tor")) assertEquals(file, emptyList<Any>(), ways(file, name))
        for ((file, name) in files(address)) assertEquals(file, listOf(address to "NONE"), ways(file, name))
        for (mark in listOf("TOR", "tor", "Tor", "i2p", "CUSTOM")) {
            for (file in listOf("#EXTM3U\n#EXTINF:-1,A [$mark]\n$address\n", "[playlist]\nFile1=$address\nTitle1=A [$mark]\n")) {
                assertEquals(file, listOf("A" to mark.uppercase()), import(file).map { it.name to it.proxyType })
            }
        }
    }

    @Test
    fun `ordinary text is read as before`() {
        val text = "My history of radios, custom made\nTry this: http://a.example/stream\nTorben's radio\nhttp://b.example/stream\n" +
            "Direct;http://c.example/stream;Jazz\nHidden http://abc.onion/stream and http://abc.i2p/stream\nhttp://tor.example/radio\nhttp://d.example:8000/;stream.mp3\n"
        val stations = import(text, "stations.txt")
        assertEquals(
            listOf(
                "http://a.example/stream" to "NONE", "http://b.example/stream" to "NONE", "http://c.example/stream;Jazz" to "NONE",
                "http://abc.onion/stream" to "TOR", "http://abc.i2p/stream" to "I2P", "http://tor.example/radio" to "NONE",
                "http://d.example:8000/;stream.mp3" to "NONE"
            ), stations.map { it.streamUrl to it.proxyType }
        )
        assertEquals(listOf("Try this", "Torben's radio"), stations.take(2).map { it.name })
        assertEquals(listOf("http://a.example/my show.mp3" to "NONE"), ways("http://a.example/my show.mp3\n", "a.m3u"))
    }

    @Test
    fun `a list of local music has no error for every line`() {
        assertEquals(emptyList<String>(), read("Music/1.mp3\nMusic/2.mp3\n".byteInputStream(), "music.m3u").errors)
        assertEquals(emptyList<String>(), read("[playlist]\nFile1=Music/1.mp3\n".byteInputStream(), "music.pls").errors)
    }

    @Test
    fun `an export with many covers can be imported again`() {
        mockkStatic(Uri::class, Base64::class)
        mockkObject(OwnPictures)
        try {
            every { Uri.parse(any()) } returns mockk()
            every { OwnPictures.smaller(any(), any()) } returns null
            val cover = "a".repeat(2_700_000)
            every { Base64.encodeToString(any(), any()) } returns cover
            every { context.contentResolver.getType(any()) } returns "image/png"
            every { context.contentResolver.openInputStream(any()) } answers { byteArrayOf(1).inputStream() }
            for (format in FileFormat.entries) {
                var size = 0L
                var last = ""
                val out = object : java.io.OutputStream() {
                    override fun write(b: Int) { size++ }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        size += len
                        last = (last + String(b, off, len)).takeLast(1000)
                    }
                }
                val list = List(30) { direct.copy(coverArtUri = "content://cover") }
                when (format) {
                    FileFormat.CSV -> StationImportExport.exportToCsv(context, list, out)
                    FileFormat.JSON -> StationImportExport.exportToJson(context, list, out)
                    FileFormat.M3U -> StationImportExport.exportToM3u(context, list, out)
                    FileFormat.PLS -> StationImportExport.exportToPls(context, list, out)
                }
                assertTrue("$format $size", size in 25_000_000..34_000_000)
                assertTrue("$format", last.contains("content://cover"))
            }
        } finally {
            unmockkStatic(Uri::class, Base64::class)
            unmockkObject(OwnPictures)
        }
    }

    @Test
    fun `a file with the wrong ending is read by its content`() {
        assertEquals(listOf("A"), import("#EXTM3U\n#EXTINF:-1,A\nhttp://radio.example/a\n", "a.csv").map { it.name })
        assertEquals(listOf("A"), import("[playlist]\nFile1=http://radio.example/a\nTitle1=A\n", "a.m3u").map { it.name })
        assertEquals(listOf("http://a.example/1", "http://b.example/2"), import("http://a.example/1\nhttp://b.example/2\n", "a.m3u").map { it.streamUrl })
        for (name in listOf("a.csv", "a.pls", "a.json")) assertEquals(
            name, listOf("http://a.example/1", "http://b.example:8000/;"),
            import("http://a.example/1\n\nhttp://b.example:8000/;\n", name).map { it.streamUrl }
        )
    }

    @Test
    fun `skipped addresses are reported`() {
        for (file in listOf(
            "#EXTM3U\nHTTP://radio.example/a\nmms://radio.example/b\n",
            "[playlist]\nFile1=HTTP://radio.example/a\nFile2=mms://radio.example/b\n"
        )) {
            val result = read(file.byteInputStream())
            assertEquals(file, listOf("HTTP://radio.example/a"), result.stations.map { it.streamUrl })
            assertEquals(file, listOf("Entry 2: Invalid URL"), result.errors)
        }
        assertEquals(1, import("[\"HTTP://radio.example/a\"]").size)
    }

    @Test
    fun `names of old windows players keep their letters`() {
        val file = "#EXTM3U\n#EXTINF:-1,Radio Zürich\nhttp://radio.example/a\n"
        for (charset in listOf(Charsets.UTF_8, charset("windows-1252"))) {
            assertEquals("$charset", "Radio Zürich", read(file.toByteArray(charset).inputStream()).stations.single().name)
        }
    }

    @Test
    fun `no name is empty or cut`() {
        val m3u = "#EXTM3U\nhttp://radio.example:8000/\n#EXTINF:-1,\nhttp://radio.example/live.mp3\n" +
            "#EXTINF:-1 group-title=\"Pop, Rock\",Radio X, the best\nhttp://radio.example/a\n" +
            "#EXTINF:-1 name=\"A,Radio Y\nhttp://radio.example/b\n"
        assertEquals(listOf("radio.example", "live", "Radio X, the best", "Radio Y"), import(m3u).map { it.name })
        val pls = "[playlist]\nFile1=http://radio.example:8000/\nFile2=http://radio.example/\nTitle2=[Tor]\n"
        assertEquals(listOf("radio.example", "radio.example"), import(pls).map { it.name })
    }

    @Test
    fun `a file that is far too large is refused`() {
        var given = 0L
        val endless = object : InputStream() {
            override fun read() = 'a'.code
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                given += len
                check(given < 100_000_000) { "read on and on" }
                b.fill('a'.code.toByte(), off, off + len)
                return len
            }
        }
        assertEquals(listOf("Could not open file"), read(endless).errors)
        val full = object : InputStream() {
            override fun read(): Int = throw OutOfMemoryError()
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw OutOfMemoryError()
        }
        assertEquals(listOf("Could not open file"), read(full).errors)
    }

    @Test
    fun `json keeps the proxy type under each of its names or refuses the station`() {
        fun file(fields: String) = """[{"name":"A","url":"http://a.example/stream"$fields}]"""
        for (key in listOf("proxyType", "proxytype", "proxy_type", "proxy")) {
            assertEquals(key, listOf("http://a.example/stream" to "TOR"), ways(file(""","$key":"tor""""), "a.json"))
        }
        for (none in listOf("", ""","proxy":null""", ""","proxy":false""", ""","proxyType":"NONE"""")) {
            assertEquals(none, listOf("http://a.example/stream" to "NONE"), ways(file(none), "a.json"))
        }
        val other = read(file(""","proxy":"127.0.0.1:9050"""").byteInputStream(), "a.json")
        assertEquals(0, other.stations.size)
        assertEquals(1, other.errors.size)
    }

    @Test
    fun `json is written station by station`() {
        val out = ByteArrayOutputStream()
        val written = mutableListOf<Int>()
        mockkStatic(Uri::class, Base64::class)
        try {
            every { Uri.parse(any()) } returns mockk()
            every { Base64.encodeToString(any(), any()) } returns "a".repeat(100_000)
            every { context.contentResolver.getType(any()) } returns "image/png"
            every { context.contentResolver.openInputStream(any()) } answers { written += out.size(); byteArrayOf(1).inputStream() }
            StationImportExport.exportToJson(context, List(2) { direct.copy(coverArtUri = "content://cover") }, out)
        } finally {
            unmockkStatic(Uri::class, Base64::class)
        }
        assertTrue("$written", written[0] == 0 && written[1] > 50_000)
        assertEquals(2, JSONObject(out.toString("UTF-8")).getJSONArray("stations").length())
    }

    @Test
    fun `a station with an unknown proxy is refused in every format`() {
        for (proxy in listOf("SOCKS5", "127.0.0.1:9050", "over Tor", "http://10.0.0.1:8080")) {
            val files = mapOf(
                "a.csv" to "name,url,proxy\nA,http://a.example/stream,$proxy\nB,http://b.example/stream,tor\nC,http://c.example/stream,direct\n",
                "a.m3u" to "#EXTM3U\n#EXTINF:-1,A\n#I2PRADIO:proxyType=$proxy\nhttp://a.example/stream\n#EXTINF:-1,B [Tor]\nhttp://b.example/stream\nhttp://c.example/stream\n",
                "a.pls" to "[playlist]\nFile1=http://a.example/stream\n; I2PRADIO:proxyType=$proxy\nFile2=http://b.example/stream\nTitle2=B [Tor]\nFile3=http://c.example/stream\n"
            )
            for ((name, file) in files) {
                val result = read(file.byteInputStream(), name)
                assertEquals("$name $proxy", listOf("http://b.example/stream" to "TOR", "http://c.example/stream" to "NONE"), result.stations.map { it.streamUrl to it.proxyType })
                assertEquals("$name $proxy", 1, result.errors.size)
            }
        }
    }

    /** Android can't read a row of over 2 MB, and then the library does not open again. */
    @Test
    fun `no text of a file is stored at any length`() {
        val long = "x".repeat(3_000_000)
        fun station(name: String = "A", url: String = "http://a.example/stream", genre: String = "Jazz", cover: String? = null, host: String = "") = RadioStation(
            name = name, streamUrl = url, genre = genre, coverArtUri = cover, useProxy = host.isNotEmpty(), proxyType = if (host.isEmpty()) "NONE" else "CUSTOM", proxyHost = host
        )
        for (format in FileFormat.entries) {
            val name = "a.${format.extension}"
            val cut = import(export(format, station(name = long), station(genre = long), station(cover = "http://a.example/$long")), name)
            assertEquals("$format", 3, cut.size)
            assertTrue("$format", cut.all { it.name.length + it.genre.length + it.coverArtUri.orEmpty().length < 1000 })
            val refused = read(export(format, station(url = "http://a.example/$long"), station(host = long), station(name = "good")).byteInputStream(), name)
            assertEquals("$format", listOf("good"), refused.stations.map { it.name })
            assertEquals("$format", 2, refused.errors.size)
            assertTrue("$format", refused.errors.all { it.length < 1000 })
        }
        val text = read("My radio:\nhttp://a.example/stream/$long\nhttp://b.example/stream\nand more\n".byteInputStream())
        assertEquals(listOf("http://b.example/stream"), text.stations.map { it.streamUrl })
        assertTrue(read("no json $long".byteInputStream(), "a.json").errors.all { it.length < 1000 })
    }

    @Test
    fun `a line break in a field does not cost the station`() {
        val stations = arrayOf(direct.copy(name = "Two\nlines"), direct.copy(genre = "Jazz\r\nand \"more\""), direct.copy(name = "Old\rMac"), direct)
        for (format in FileFormat.entries) {
            val back = import(export(format, *stations))
            assertEquals("$format", listOf("Two lines", "Direct", "Old Mac", "Direct"), back.map { it.name })
            assertEquals("$format", listOf("Jazz", "Jazz and \"more\"", "Jazz", "Jazz"), back.map { it.genre })
            assertEquals("$format", List(4) { direct.streamUrl }, back.map { it.streamUrl })
        }
    }

    @Test
    fun `a quote that is never closed costs one row`() {
        val result = read("name,url\n\"A,http://a.example/stream\nB,http://b.example/stream\n12\" Mix,http://c.example/stream\n\"D\",http://d.example/stream\n".byteInputStream(), "a.csv")
        assertEquals(listOf("B", "D"), result.stations.map { it.name })
        assertEquals(2, result.errors.size)
    }
}
