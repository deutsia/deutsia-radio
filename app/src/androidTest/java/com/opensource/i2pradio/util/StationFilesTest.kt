package com.opensource.i2pradio.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Files with stations, from strangers and from the app itself, with the real library, pictures and JSON of Android. */
class StationFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)
    private val file = File(context.cacheDir, "stations_of_a_test")
    private val folder = File(context.filesDir, "imported_covers")

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add("Of the test")
    }

    @After
    fun tearDown() {
        file.delete()
        own.end()
    }

    private fun read(text: String): StationImportExport.ImportResult {
        file.writeText(text)
        return StationImportExport.importFromUri(context, Uri.fromFile(file))
    }

    private fun export(vararg stations: RadioStation, out: OutputStream = ByteArrayOutputStream()): String {
        StationImportExport.exportToJson(context, stations.toList(), out)
        return out.toString()
    }

    private fun covers(json: String): List<String?> = JSONObject(json).getJSONArray("stations").let { all ->
        List(all.length()) { i -> all.getJSONObject(i).run { if (isNull("coverArtUri")) null else getString("coverArtUri") } }
    }

    private fun bytesOf(cover: String?) = Base64.decode(cover!!.substringAfter("base64,"), Base64.DEFAULT)

    private fun station(name: String, cover: String? = null) = RadioStation(name = name, streamUrl = "http://127.0.0.1:9/$name", coverArtUri = cover)

    private fun picture(side: Int): ByteArray {
        val random = Random(1)
        val bitmap = Bitmap.createBitmap(IntArray(side * side) { random.nextInt() or (0xFF shl 24) }, side, side, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test
    fun aDeeplyNestedFileIsOnlyUnreadable() {
        for (text in listOf("[".repeat(300_000), """{"stations":""" + "[".repeat(300_000), """{"a":""".repeat(100_000))) {
            val result = read(text)
            assertTrue(result.stations.isEmpty())
            assertFalse(result.errors.isEmpty())
        }
    }

    @Test
    fun nullIsNoWord() {
        val stations = read(
            """[{"name":null,"title":"A","streamUrl":null,"url":"http://a.example/s","genre":null,"proxyType":"TOR","proxyHost":null},
                {"name":"B","url":"http://b.example/s","genre":"null and void","proxy":null},{"name":"C","url":null}]"""
        ).also { assertEquals(1, it.errors.size) }.stations
        assertEquals(listOf("A", "B"), stations.map { it.name })
        assertEquals(listOf("http://a.example/s", "http://b.example/s"), stations.map { it.streamUrl })
        assertEquals(listOf("Other", "null and void"), stations.map { it.genre })
        assertEquals(listOf("127.0.0.1", ""), stations.map { it.proxyHost })
    }

    /** An earlier version could import a text that Android can't read again. */
    @Test
    fun aLibraryWithAnEndlessTextOpensAgain() {
        own.add("Good")
        RadioDatabase.getDatabase(context).openHelper.writableDatabase.run {
            execSQL("INSERT INTO browse_history (radioBrowserUuid, visitedAt, stationName, streamUrl, country, genre) VALUES ('a', 1, 'Seen', 'http://s.example', '', ''), ('b', 2, 'Seen', 'http://s.example', '', '')")
            for (column in listOf("name", "genre", "coverArtUri", "homepage", "streamUrl")) {
                own.add("Long $column")
                execSQL("UPDATE radio_stations SET $column = 'http://' || replace(hex(zeroblob(1500000)), '0', 'x') WHERE name = 'Long $column'")
            }
            execSQL("UPDATE browse_history SET stationName = replace(hex(zeroblob(1500000)), '0', 'x') WHERE radioBrowserUuid = 'b'")
        }
        own.close()
        own.restart()
        runBlocking {
            val dao = RadioDatabase.getDatabase(context).radioDao()
            val all = dao.getAllStationsSync()
            assertEquals(7, all.size)
            assertEquals(OwnLibrary.station("Good").streamUrl, all.single { it.name == "Good" }.streamUrl)
            assertEquals(listOf("a"), dao.getBrowseHistory().map { it.radioBrowserUuid })
        }
    }

    @Test
    fun aStationOfADirectoryIsStoredWithShortTexts() = runBlocking {
        val long = "x".repeat(3_000_000)
        RadioRepository(context).insertStation(station(long, "http://a.example/$long").copy(streamUrl = "http://a.example/s", homepage = long, genre = long))
        val saved = RadioRepository(context).getAllStationsSync().last { it.streamUrl == "http://a.example/s" }
        assertTrue(saved.name.isNotEmpty() && saved.name.length + saved.genre.length + saved.homepage.length < 2000)
        assertNull(saved.coverArtUri)
    }

    @Test
    fun aFileCanNotNameAFileOfTheApp() {
        val secret = File(context.applicationInfo.dataDir, "shared_prefs/DeutsiaRadioPrefs.xml").apply { assertTrue(exists()) }
        val addresses = listOf(Uri.fromFile(secret).toString(), secret.path, "FILE://${secret.path}", "content://${context.packageName}.recordings/a", "file:///imported_covers/..", "hidden://picture/a", "content://media/external/images/media/1")
        val stations = read(addresses.joinToString(",", "[", "]") { """{"name":"A","url":"http://a.example/s","coverArtUri":"$it"}""" }).stations
        assertEquals(addresses.map { null }, stations.map { it.coverArtUri })
        // Neither does one that an earlier version has stored
        val picture = File(context.filesDir, "secret.png").apply { writeBytes(picture(10)) }
        try {
            val stored = (addresses + Uri.fromFile(picture).toString()).map { station("A", it) }.toTypedArray()
            assertFalse("data:" in export(*stored))
        } finally {
            picture.delete()
        }
    }

    @Test
    fun ownPicturesComeBack() {
        val bytes = picture(20)
        val uri = OwnPictures.save(context, bytes, "png")
        val inFile = covers(export(station("A", uri), station("B", "http://a.example/logo.png")))
        assertArrayEquals(bytes, bytesOf(inFile[0]))
        assertEquals("http://a.example/logo.png", inFile[1])
        val back = read(export(station("A", uri))).stations.single().coverArtUri!!
        assertArrayEquals(bytes, OwnPictures.open(context, back)!!.use { it.readBytes() })
        // Files of 1.9.1 have the address of a large one
        val old = read("""[{"name":"A","url":"http://a.example/s","coverArtUri":"$uri"}]""").stations.single().coverArtUri!!
        assertArrayEquals(bytes, OwnPictures.open(context, old)!!.use { it.readBytes() })
    }

    @Test
    fun aLargePictureIsInTheBackup() {
        val bytes = picture(1200)
        assertTrue(bytes.size > 3_000_000)
        fun check() {
            val cover = covers(export(station("A", OwnPictures.save(context, bytes, "png")))).single()
            assertTrue("$cover".take(50), cover.orEmpty().startsWith("data:image/"))
            val small = bytesOf(cover)
            assertTrue(small.size < 2_000_000)
            BitmapFactory.decodeByteArray(small, 0, small.size).let { assertTrue(it.width == it.height && it.width in 500..1200) }
        }
        check()
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
        check()
    }

    @Test
    fun anExportThatLosesTheLibraryFails() {
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
        val stations = List(3) { station("$it", OwnPictures.save(context, picture(200), "png")) }.toTypedArray()
        val leaving = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (size() == 0) LibraryLock.lock(context)
                super.write(b, off, len)
            }
        }
        assertTrue(runCatching { export(*stations, out = leaving) }.isFailure)
    }

    @Test
    fun aPictureThatCanNotBeReadIsCounted() {
        val gone = Uri.fromFile(File(folder, "gone.png")).toString()
        val stations = listOf(station("A", gone), station("B", OwnPictures.save(context, picture(20), "png")), station("C"))
        val out = ByteArrayOutputStream()
        assertEquals(1, StationImportExport.exportToJson(context, stations, out))
        assertEquals(1, StationImportExport.exportToCsv(context, stations, out))
        assertEquals(1, StationImportExport.exportToM3u(context, stations, out))
        assertEquals(1, StationImportExport.exportToPls(context, stations, out))
    }

    @Test
    fun aBackupGivesBackBothStationsOfOneAddress() = runBlocking {
        val library = RadioRepository(context)
        val stations = listOf(
            RadioStation(name = "Direct", streamUrl = "http://twice.example/s"),
            RadioStation(name = "Over Tor", streamUrl = "http://twice.example/s", useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9050),
            RadioStation(name = "Hidden", streamUrl = "http://hidden.onion/s"),
            RadioStation(name = "Hidden again", streamUrl = "http://hidden.onion/s")
        )
        stations.forEach { library.insertStation(it) }
        suspend fun ids() = library.getAllStationsSync().associate { it.name to it.id }
        val before = ids()
        val file = export(*library.getStationsByCustomOrderSync().toTypedArray())
        assertEquals(5, library.importStations(read(file).stations, replaceExisting = true))
        assertEquals(before, ids())
        library.deleteStationsByIds(before.values.toList())
        // Without replacing, the same way to the same address is one station
        assertEquals(4, library.importStations(read(file).stations, replaceExisting = false))
    }

    @Test
    fun picturesOfNobodyGoWithoutEncryption() {
        fun picture(age: Long, name: String = "png") = OwnPictures.save(context, byteArrayOf(1, 2, 3), name).also {
            File(folder, OwnPictures.nameOf(it)!!).setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(age))
        }
        fun there() = folder.list().orEmpty().toSet()
        val used = picture(30)
        val unused = picture(30)
        val new = picture(1)
        runBlocking { RadioRepository(context).insertStation(station("A", used)) }
        own.close()
        own.restart()
        RadioDatabase.getDatabase(context)
        val end = System.currentTimeMillis() + 10_000
        while (OwnPictures.nameOf(unused) in there() && System.currentTimeMillis() < end) Thread.sleep(50)
        assertEquals(setOf(OwnPictures.nameOf(used), OwnPictures.nameOf(new)), there())
    }

    private companion object {
        const val PASSWORD = "a password of a test"
    }
}
