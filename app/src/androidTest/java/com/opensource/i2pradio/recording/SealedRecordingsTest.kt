package com.opensource.i2pradio.recording

import android.net.Uri
import android.system.Os
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.playback.RecordingPlayer
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryRows
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.RecordingKeys
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import com.opensource.i2pradio.utils.SealedFile
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Recordings of an encrypted library: the same sound as in ordinary files, and nothing of it outside of the app. */
@SdkSuppress(minSdkVersion = 29)
class SealedRecordingsTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val own = OwnLibrary(context)
    private val rule = PreferencesHelper.getForceFlags(context)
    private val folder = RecordingKeys.folder(context)
    private val servers = mutableListOf<AutoCloseable>()
    private val runs = mutableListOf<Run>()
    private lateinit var before: Set<Uri>

    private fun asset(path: String): ByteArray? = runCatching { test.context.assets.open("streams$path").use(InputStream::readBytes) }.getOrNull()

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        PreferencesHelper.setForceFlags(context, ForceFlags())
        own.add("Eins", "Zwei")
        own.setPassword(PASSWORD)
        before = SavedRecordings.ordinary(context).map { it.uri }.toSet()
    }

    @After
    fun tearDown() {
        LibraryLock.afterStep = {}
        runs.forEach { it.session.stop() }
        servers.forEach { it.close() }
        wait("the end of all recordings") { !RecordingEngine.isRunning }
        ordinary().forEach { SavedRecordings.delete(context, it) }
        own.end()
        PreferencesHelper.setForceFlags(context, rule)
    }

    private fun ordinary() = SavedRecordings.ordinary(context).filter { it.uri !in before }
    private fun sealed() = SealedRecordings.list(context).recordings
    private fun bytes(recording: KeptRecording): ByteArray = ByteArrayOutputStream().also { out ->
        val sealed = recording.sealed
        if (sealed == null) context.contentResolver.openInputStream(recording.uri)!!.use { it.copyTo(out) }
        else SealedRecordings.open(context, sealed.file).use { it.readAll { data, count -> out.write(data, 0, count) } }
    }.toByteArray()

    private fun encrypt() {
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
    }

    private fun logOut() {
        LibraryLock.lock(context)
        own.restart()
    }

    private fun source(url: String) = RecordingSource(1, StationRoute(url, ProxyType.NONE, ProxySettings()), hlsHint = false, codecHint = "",
        // Otherwise it is looked at first, which counts as a visit
        kind = StreamKind.PROGRESSIVE.takeIf { url.endsWith("/live") })

    private inner class Run(val session: RecordingSession) {
        val hasStarted = CountDownLatch(1)
        private val hasEnded = CountDownLatch(1)
        private lateinit var result: RecordingResult

        init {
            runs += this
            RecordingEngine(context).start(session, onFirstByte = hasStarted::countDown) {
                result = it
                hasEnded.countDown()
            }
        }

        fun end(seconds: Long = 60): RecordingResult {
            assertTrue("It does not end", hasEnded.await(seconds, TimeUnit.SECONDS))
            return result
        }
    }

    private fun run(url: String, name: String = "Eins") = Run(RecordingSession(RecordingSession.newId(), name, source(url)))

    private fun wait(what: String, isThere: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (!isThere()) {
            assertTrue("Waited too long for $what", System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    /** All files of a station, as they are on a server. */
    private fun files() = AssetServer(test.context).also { servers += it }

    @Test
    fun theSoundIsTheSameInEveryFormat() {
        val server = files()
        val streams = listOf("/a.mp3", "/a.aac", "/a.ogg", "/hls/live.m3u8", "/hls4/live.m3u8", "/dash/live.mpd")
        val plain = streams.associateWith { path ->
            val known = ordinary().map { it.uri }
            val result = run(server.url + path).end()
            assertNull("$path ${result.error}", result.error)
            bytes(ordinary().single { it.uri !in known }).also { assertTrue(path, it.size > 15_000) }
        }
        assertFalse("nothing changes without encryption", folder.exists())
        ordinary().forEach { SavedRecordings.delete(context, it) }

        encrypt()
        for (path in streams) {
            val result = run(server.url + path).end()
            assertNull(path, result.error)
            assertEquals("no name of a file", "", result.files.single().path)
            val recording = sealed().single()
            assertArrayEquals(path, plain[path], bytes(recording))
            assertEquals(plain[path]!!.size.toLong(), recording.bytes)
            assertEquals("Eins", recording.title)
            assertTrue(recording.sealed!!.isWhole)
            assertEquals("whole MiB", 0L, recording.sealed!!.file.length() % (1 shl 20))
            assertEquals("a date that says nothing", 1_577_836_800_000L, recording.sealed!!.file.lastModified())
            plays(recording, path)
            assertTrue(SavedRecordings.delete(context, recording))
        }
        assertEquals(emptyList<KeptRecording>(), ordinary())
        assertEquals(listOf("public"), folder.list()!!.toList())
    }

    /** It is heard from the beginning, and from the middle if the format can do that. */
    private fun plays(recording: KeptRecording, path: String) {
        lateinit var player: RecordingPlayer
        test.runOnMainSync { player = RecordingPlayer(context, SealedRecordings.open(context, recording.sealed!!.file), recording.sealed!!.millis) }
        fun position(): Long {
            test.runOnMainSync { player.look() }
            assertFalse(path, player.hasFailed)
            return player.position
        }
        try {
            wait("the sound of $path") { position() in 300..5_000 && player.isPlaying }
            android.util.Log.i("SealedTest", "$path jumps ${player.canJump}, length ${player.length}")
            if (player.canJump) {
                assertTrue("$path ${player.length}", player.length in 11_000..13_500)
                test.runOnMainSync { player.jump(8_000) }
                wait("the middle of $path") { position() in 8_100..11_000 }
            }
            test.runOnMainSync { player.toggle() }
            wait("the pause") { position(); !player.isPlaying }
        } finally {
            test.runOnMainSync { player.close() }
        }
    }

    private fun sealed(format: String, data: ByteArray, millis: Long): KeptRecording {
        SealedRecordings.begin(context, RecordingKeys.publicKey(context)!!, SealedRecordings.metaOf("Eins", "", format, true, 1), isRecording = false).run {
            writer.write(data)
            writer.finish(millis)
            close(keeps = true)
        }
        return sealed().single()
    }

    /** Played to its end, and again. It cannot be jumped in, and the length is what was recorded. */
    private fun playsAgainFromTheStart(recording: KeptRecording) {
        lateinit var player: RecordingPlayer
        test.runOnMainSync { player = RecordingPlayer(context, SealedRecordings.open(context, recording.sealed!!.file), recording.sealed!!.millis) }
        fun position(): Long {
            test.runOnMainSync { player.look() }
            assertFalse(player.hasFailed)
            return player.position
        }
        try {
            repeat(2) {
                wait("the sound, time $it") { position() in 300..3_000 && player.isPlaying }
                assertFalse(player.canJump)
                assertTrue("${player.length}", player.length in 11_900..12_100)
                val began = System.nanoTime()
                wait("the end, time $it") { position() in 11_000..13_500 && !player.isPlaying }
                assertTrue("all of it", System.nanoTime() - began > 7_000_000_000)
                test.runOnMainSync { player.toggle() }
            }
        } finally {
            test.runOnMainSync { player.close() }
        }
    }

    /** The pieces count from when the station began, three hours ago. */
    @Test
    fun aRecordingOfPiecesIsPlayedAgainFromItsStart() {
        encrypt()
        run("${files().url}/dash/live.mpd").end()
        val data = bytes(sealed().single())
        SealedRecordings.delete(sealed().single().sealed!!.file)
        val buffer = java.nio.ByteBuffer.wrap(data)
        for (i in 0 until data.size - 16) if (String(data, i, 4, Charsets.ISO_8859_1) == "tfdt") {
            if (data[i + 4].toInt() == 1) buffer.putLong(i + 8, buffer.getLong(i + 8) + 10_800L * 48_000) else buffer.putInt(i + 8, buffer.getInt(i + 8) + 10_800 * 48_000)
        }
        playsAgainFromTheStart(sealed("m4a", data, 12_000))
    }

    @Test
    fun anOggOfAStationThatHasRunForHoursHasItsOwnLength() {
        encrypt()
        val data = asset("/a.ogg")!!
        val buffer = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until data.size - 27) if (String(data, i, 4, Charsets.ISO_8859_1) == "OggS" && buffer.getLong(i + 6) > 0) {
            buffer.putLong(i + 6, buffer.getLong(i + 6) + 10_800L * 48_000)
        }
        playsAgainFromTheStart(sealed("ogg", data, 12_000))
    }

    @Test
    fun aRecordingBeginsWhileItIsLockedAndIsReadAfterTheLogin() {
        encrypt()
        val server = files()
        runBlockingUpdate("Zwei", "${server.url}/a.mp3")
        logOut()
        assertTrue(RadioDatabase.isLocked(context))
        val result = run("${server.url}/a.mp3", "").end()
        assertNull(result.error)
        assertEquals("nothing is listed while it is locked", 0, SealedRecordings.list(context).recordings.size)
        val file = folder.listFiles()!!.single { it.name != "public" }
        val all = file.readBytes()
        for (word in listOf("127.0.0.1", "a.mp3", "Zwei", "station")) assertFalse(word, String(all, Charsets.ISO_8859_1).contains(word))
        own.logIn(PASSWORD)
        val recording = sealed().single()
        assertEquals("the library knows its name", "Zwei", recording.title)
        assertArrayEquals(asset("/a.mp3"), bytes(recording))
    }

    /** Those of a schedule begin without the name, because its copy is outside of the library. */
    @Test
    fun aRecordingKeepsTheNameOfItsStation() {
        encrypt()
        val server = files()
        runBlockingUpdate("Zwei", "${server.url}/a.mp3")
        run("${server.url}/a.mp3", "").end()
        logOut()
        run("${server.url}/a.mp3", "").end()
        own.logIn(PASSWORD)
        assertEquals(listOf("Zwei", "Zwei"), sealed().map { it.title })
        runBlockingUpdate("Zwei", "http://radio.invalid/new")
        assertEquals("another address", listOf("Zwei", "Zwei"), sealed().map { it.title })
        logOut()
        own.logIn(PASSWORD)
        assertEquals("the next login", listOf("Zwei", "Zwei"), sealed().map { it.title })
        own.setEncrypted(PASSWORD, false)
        own.restart()
        own.names()
        assertEquals("plain", listOf("Zwei", "Zwei"), sealed().map { it.title })
    }

    private fun runBlockingUpdate(name: String, url: String) = kotlinx.coroutines.runBlocking {
        RadioDatabase.getDatabase(context).radioDao().run { updateStation(getAllStationsSync().first { it.name == name }.copy(streamUrl = url)) }
    }

    /** Bytes that are the same for every listener. */
    private fun noise(size: Int, seed: Long = 7) = ByteArray(size).also { Random(seed).nextBytes(it); it[0] = 0xFF.toByte(); it[1] = 0xFB.toByte() }

    private fun live(type: String = "audio/mpeg", body: (Int) -> ByteArray?): LocalServer {
        val visits = AtomicInteger()
        return LocalServer {
            val part = body(visits.getAndIncrement())
            val out = it.getOutputStream()
            if (part == null) out.write("HTTP/1.1 503 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            else out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nConnection: close\r\n\r\n".toByteArray() + part)
        }.also { servers += it }
    }

    @Test
    fun itGoesOnInTheSameFileAfterTheConnectionWasLost() {
        encrypt()
        val parts = listOf(noise(100_000, 1), noise(200_000, 2), noise(70_001, 3))
        val server = live { parts.getOrNull(it) }
        val run = run("${server.url}/live")
        wait("all parts") { server.visits.get() > 3 }
        run.session.stop()
        assertNull(run.end().error)
        assertArrayEquals(parts[0] + parts[1] + parts[2], bytes(sealed().single()))
    }

    @Test
    fun anotherStationWithAnotherFormatGetsAnotherFile() {
        encrypt()
        val first = noise(150_000)
        val a = live { if (it == 0) first else null }
        val b = files()
        val run = run("${a.url}/live")
        wait("the first") { a.visits.get() > 1 }
        run.session.switchTo(source("${b.url}/a.ogg"))
        assertNull(run.end().error)
        val all = sealed().sortedBy { it.fileName.substringAfterLast('.') }
        assertEquals(listOf("mp3", "ogg"), all.map { it.sealed!!.format })
        assertArrayEquals(first, bytes(all[0]))
        assertArrayEquals(asset("/a.ogg"), bytes(all[1]))
    }

    @Test
    fun anHourAtFullSpeed() {
        encrypt()
        val block = noise(1_000_000)
        // 128 kbit/s
        val server = LocalServer {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 57600000\r\nConnection: close\r\n\r\n".toByteArray())
            repeat(57) { _ -> out.write(block) }
            out.write(block, 0, 600_000)
        }.also { servers += it }
        val began = System.nanoTime()
        assertNull(run("${server.url}/live").end(400).error)
        val recorded = System.nanoTime()
        val recording = sealed().single()
        val listed = System.nanoTime()
        assertEquals(57_600_000L, recording.bytes)
        val wanted = MessageDigest.getInstance("SHA-256").apply { repeat(57) { update(block) }; update(block, 0, 600_000) }.digest()
        val got = MessageDigest.getInstance("SHA-256")
        SealedRecordings.open(context, recording.sealed!!.file).use { it.readAll { data, count -> got.update(data, 0, count) } }
        assertArrayEquals(wanted, got.digest())
        android.util.Log.i("SealedTest", "An hour: written ${(recorded - began) / 1_000_000} ms, listed ${(listed - recorded) / 1_000_000} ms, read ${(System.nanoTime() - listed) / 1_000_000} ms")
    }

    /** What is there when the app dies at any moment. */
    @Test
    fun whatWasWrittenIsGoodWhenTheAppDies() {
        encrypt()
        val sound = noise(400_000)
        val server = live { if (it == 0) sound else null }
        val run = run("${server.url}/live")
        wait("the sound") { server.visits.get() > 1 }
        val file = folder.listFiles()!!.single { it.name != "public" }
        assertEquals("not while it is written", 0, sealed().size)
        val dead = File(folder, "0".repeat(32))
        file.copyTo(dead)
        // A block that was half on the disk, and one that never got anything
        dead.appendBytes(ByteArray(1000) { 5 })
        val empty = File(folder, "1".repeat(32)).apply { writeBytes(ByteArray(SealedFile.BLOCK)) }
        run.session.stop()
        run.end()
        SealedRecordings.tidy(context)
        assertFalse(empty.exists())
        val (whole, cut) = sealed().partition { it.sealed!!.isWhole }
        assertArrayEquals(sound, bytes(whole.single()))
        val got = bytes(cut.single())
        assertEquals("all but the last block", 400_000 / SealedFile.DATA * SealedFile.DATA, got.size)
        assertArrayEquals(sound.copyOf(got.size), got)
        assertEquals(1_577_836_800_000L, dead.lastModified())
    }

    @Test
    fun aFullStorageKeepsWhatIsThere() {
        encrypt()
        val block = noise(1_000_000)
        val server = LocalServer {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 100000000\r\nConnection: close\r\n\r\n".toByteArray())
            repeat(100) { _ -> out.write(block) }
        }.also { servers += it }
        val filler = File(context.cacheDir, "filler")
        try {
            java.io.RandomAccessFile(filler, "rw").use { Os.posix_fallocate(it.fd, 0, filler.usableSpace - 6_000_000) }
            val result = run("${server.url}/live").end(120)
            assertNotNull(result.error)
            assertEquals(1, result.files.size)
        } finally {
            filler.delete()
        }
        val recording = sealed().single()
        assertFalse(recording.sealed!!.isWhole)
        assertTrue("${recording.bytes}", recording.bytes in 100_000..20_000_000)
        val got = bytes(recording)
        for (i in 0 until got.size / 1_000_000) assertArrayEquals(block, got.copyOfRange(i * 1_000_000, (i + 1) * 1_000_000))
    }

    @Test
    fun recordingsOutliveAnotherPasswordAndTheEndOfTheEncryption() {
        encrypt()
        val server = files()
        run("${server.url}/a.mp3").end()
        own.changePassword(PASSWORD, OTHER)
        own.restart()
        own.logIn(OTHER)
        run("${server.url}/a.ogg").end()
        fun good(step: String) = assertEquals(step, listOf("/a.mp3", "/a.ogg").map { asset(it)!!.toList() }, sealed().sortedBy { it.sealed!!.format }.map { bytes(it).toList() })
        good("changed")
        // Somebody may have the old library and its password
        fun haveNewKey(step: String) = assertEquals(step, setOf(SealedFile.idOf(RecordingKeys.publicKey(context)!!)), folder.listFiles()!!.filter { it.name != "public" }.map(SealedFile::idOf).toSet())
        haveNewKey("changed")
        own.setEncrypted(OTHER, false)
        own.restart()
        own.names()
        good("plain")
        run("${server.url}/a.aac").end()
        assertEquals("a plain library makes ordinary files", 1, ordinary().size)
        own.setEncrypted(OTHER, true)
        own.restart()
        own.logIn(OTHER)
        good("encrypted again")
        haveNewKey("encrypted again")
        // Cut off in the middle, nothing is lost and the next login goes on
        own.changePassword(OTHER, PASSWORD)
        own.restart()
        LibraryLock.afterStep = { if (it == "recording copied") throw IllegalStateException("The app has ended") }
        own.logIn(PASSWORD)
        LibraryLock.afterStep = {}
        good("cut off")
        own.logIn(PASSWORD)
        good("gone on")
        haveNewKey("gone on")
        assertEquals(3, SavedRecordings.list(context).count { it.sealed != null || it.uri !in before })
    }

    /** Whoever has an old copy of the library and its password must not hear what comes later, wherever the change is cut off. */
    @Test
    fun aChangeThatIsCutOffStillBringsAnotherKey() {
        encrypt()
        val server = files()
        run("${server.url}/a.mp3").end()
        val first = RecordingKeys.publicKey(context)!!
        fun check(old: java.security.PublicKey, password: String, change: () -> Unit) {
            val moments = own.moments(change).dropWhile { it.name != "announced" }
            assertTrue("${moments.map { it.name }}", moments.map { it.name }.containsAll(listOf("settled", "recovery")))
            for (moment in moments) {
                moment.comeBack()
                val new = RecordingKeys.publicKey(context)
                assertNotNull("${moment.name}: a scheduled one can begin without a login", new)
                assertFalse(moment.name, new == old)
                assertEquals(moment.name, listOf("public"), folder.list()!!.filterNot { Regex("[0-9a-f]{32}").matches(it) })
                own.logIn(password)
                assertEquals(moment.name, new, RecordingKeys.publicKey(context))
                assertNotNull(moment.name, RecordingKeys.keyOf(RadioDatabase.getDatabase(context), SealedFile.idOf(new!!)))
                assertArrayEquals(moment.name, asset("/a.mp3"), bytes(sealed().single()))
            }
        }
        check(first, OTHER) { own.changePassword(PASSWORD, OTHER) }
        val second = RecordingKeys.publicKey(context)!!
        own.setEncrypted(OTHER, false)
        own.restart()
        own.names()
        check(second, OTHER) { own.setEncrypted(OTHER, true) }
    }

    /** Before the change counts, the library has only the old key. */
    @Test
    fun aChangeThatNeverCameKeepsTheKey() {
        encrypt()
        val first = RecordingKeys.publicKey(context)
        for (moment in own.moments { own.changePassword(PASSWORD, OTHER) }.takeWhile { it.name != "announced" }) {
            moment.comeBack()
            assertEquals(moment.name, first, RecordingKeys.publicKey(context))
            assertEquals(moment.name, listOf("public"), folder.list()!!.toList())
        }
        own.logIn(PASSWORD)
        LibraryLock.afterStep = { if (it == "named") throw java.io.IOException("Full") }
        assertEquals(Refusal.FAILED, (runCatching { own.changePassword(PASSWORD, OTHER) }.exceptionOrNull() as RefusedException).why)
        LibraryLock.afterStep = {}
        assertEquals(first, RecordingKeys.publicKey(context))
        assertEquals(listOf("public"), folder.list()!!.toList())
    }

    private fun keyRows() = LibraryRows.all(RadioDatabase.getDatabase(context).openHelper.writableDatabase, RecordingKeys.KEY)
    private fun rowOf(pair: RecordingKeys.Pair) =
        RecordingKeys.KEY + SealedFile.idOf(pair.public) to android.util.Base64.encodeToString(pair.private.encoded, android.util.Base64.NO_WRAP)

    /** Before Android 13 a key that was read again is of another class. */
    @Test
    fun aLoginKnowsItsKeyAndLeavesNoneThatNothingNeeds() {
        encrypt()
        val server = files()
        run("${server.url}/a.mp3").end()
        val first = RecordingKeys.publicKey(context)!!
        assertEquals(first, RecordingKeys.now(RadioDatabase.getDatabase(context))!!.public)
        repeat(3) {
            logOut()
            own.logIn(PASSWORD)
            assertEquals("login $it", first, RecordingKeys.publicKey(context))
            assertEquals("login $it", setOf(RecordingKeys.KEY + SealedFile.idOf(first)), keyRows().keys)
        }
        // As earlier logins have left them. One is needed by a file that can't be closed anew, one by a copy of the library.
        val (needless, ofDamaged, ofCopy) = List(3) { RecordingKeys.newPair() }
        LibraryRows.put(RadioDatabase.getDatabase(context).openHelper.writableDatabase, listOf(needless, ofDamaged, ofCopy).associate(::rowOf))
        val damaged = SealedRecordings.begin(context, ofDamaged.public, SealedRecordings.metaOf("Zwei", "", "mp3", false, 1), isRecording = false).run {
            writer.write(noise(300_000))
            writer.finish()
            close(keeps = true)
            file
        }
        java.io.RandomAccessFile(damaged, "rw").use { it.seek(SealedFile.BLOCK * 3L); it.write(ByteArray(100)) }
        val plain = File(context.cacheDir, "copy").apply { writeText("a copy") }
        val copy = File(context.getDatabasePath(RadioDatabase.NAME).path + ".test" + SealedFile.ENDING)
        try {
            SealedFile.seal(plain, copy, ofCopy.public, ofCopy.private, org.json.JSONObject())
            logOut()
            own.logIn(PASSWORD)
            assertEquals(listOf(first, ofDamaged.public, ofCopy.public).map { RecordingKeys.KEY + SealedFile.idOf(it) }.toSet(), keyRows().keys)
        } finally {
            plain.delete()
            copy.delete()
        }
        assertTrue(SealedRecordings.delete(damaged))
        // Not while something is recorded
        val sound = live { if (it == 0) noise(100_000) else null }
        val run = run("${sound.url}/live")
        assertTrue(run.hasStarted.await(20, TimeUnit.SECONDS))
        logOut()
        own.logIn(PASSWORD)
        assertEquals(3, keyRows().size)
        run.session.stop()
        run.end()
        logOut()
        own.logIn(PASSWORD)
        assertEquals(setOf(RecordingKeys.KEY + SealedFile.idOf(first)), keyRows().keys)
        assertArrayEquals(asset("/a.mp3"), bytes(sealed().single { it.bytes == asset("/a.mp3")!!.size.toLong() }))
    }

    /** An error of the storage does not mean that nobody needs the key. */
    @Test
    fun theKeyOfARecordingThatCannotBeReadStays() {
        encrypt()
        run("${files().url}/a.mp3").end()
        val file = folder.listFiles()!!.single { it.name != "public" }
        for (broken in listOf(file, folder)) {
            assertTrue(broken.setReadable(false))
            try {
                own.setEncrypted(PASSWORD, false)
                own.restart()
                own.names()
            } finally {
                assertTrue(broken.setReadable(true))
            }
            assertArrayEquals(broken.name, asset("/a.mp3"), bytes(sealed().single()))
            encrypt()
            assertArrayEquals(broken.name, asset("/a.mp3"), bytes(sealed().single()))
        }
        SealedRecordings.delete(file)
        own.setEncrypted(PASSWORD, false)
        own.restart()
        own.names()
        assertEquals("nothing needs one", emptyMap<String, String>(), com.opensource.i2pradio.utils.LibraryRows.all(RadioDatabase.getDatabase(context).openHelper.writableDatabase, "recording_key"))
    }

    /** The encryption is turned off while a login still closes the old recordings with the new key. */
    @Test
    fun aRecordingThatIsClosedAnewKeepsItsKey() {
        encrypt()
        run("${files().url}/a.mp3").end()
        own.changePassword(PASSWORD, OTHER)
        own.restart()
        LibraryLock.afterStep = {
            if (it == "recording copied") {
                LibraryLock.afterStep = {}
                own.setEncrypted(OTHER, false)
            }
        }
        own.logIn(OTHER)
        LibraryLock.afterStep = {}
        assertFalse(LibraryLock.isEncrypted(context))
        own.restart()
        own.names()
        assertArrayEquals(asset("/a.mp3"), bytes(sealed().single()))
        val rest = File(folder, "2".repeat(32) + SealedFile.UNFINISHED).apply { writeText("half a copy") }
        SealedRecordings.tidy(context)
        assertFalse(rest.exists())
    }

    // ===== The folder of the user =====

    /** It can be the folder of the camera. */
    @Test
    fun whatIsNoRecordingStaysInAFolderThatWasLent() = LentFolder(context).use { lent ->
        val others = listOf("IMG_20240101_123456.jpg", "VID_20240101_123456.mp4", "Recording_20240101_123456.m4a", "PXL_20240101_123456789.jpg", "Screenshot_20240101_123456_Chrome.jpg")
        lent.fill((others + "Eins_20261229_101112.mp3" + "Zwei_20261229_101112").joinToString(","))
        encrypt()
        val found = ordinary()
        assertEquals(listOf("Eins_20261229_101112.mp3", "Zwei_20261229_101112"), found.map { it.fileName })
        val sound = found.map { bytes(it) }
        assertEquals(0, RecordingMove.moveIn(context, found))
        assertEquals(others, lent.names())
        assertEquals(listOf("Eins", "Zwei"), sealed().map { it.title }.sorted())
        assertEquals(sound.map { it.toList() }, sealed().sortedBy { it.title }.map { bytes(it).toList() })
        assertFalse("nothing in it is ours any more", lent.isLent)
    }

    /** Android knows no ending for Opus and WebM. */
    @Test
    fun everyRecordingInTheFolderHasAnEndingAndIsListed() = LentFolder(context).use { lent ->
        lent.fill("Eins_20261229_101112,Zwei_20261229_101112.mp3,IMG_20261229_101112")
        PreferencesHelper.setRecordingDirectoryUri(context, lent.uri.toString())
        try {
            for (format in listOf("opus", "webm", "mp3")) RecordingStorage(context).create("Drei_20261229_111111", format, segmented = false).run {
                stream.use { it.write(1) }
                keep()
            }
            val new = lent.names().drop(3)
            assertEquals(listOf("Drei_20261229_111111.opus", "Drei_20261229_111111.webm", "Drei_20261229_111111.mp3"), new)
            assertEquals((listOf("Eins_20261229_101112", "Zwei_20261229_101112.mp3") + new).toSet(), ordinary().map { it.fileName }.toSet())
        } finally {
            PreferencesHelper.setRecordingDirectoryUri(context, null)
        }
    }

    @Test
    fun aFolderIsOnlyGivenBackIfNothingNeedsIt() = LentFolder(context).use { lent ->
        PreferencesHelper.setRecordingDirectoryUri(context, lent.uri.toString())
        encrypt()
        assertTrue("it has a recording", lent.isLent)
        lent.fill("")
        val sealed = run("${live { if (it == 0) noise(100_000) else null }.url}/live")
        assertTrue(sealed.hasStarted.await(20, TimeUnit.SECONDS))
        own.logIn(PASSWORD)
        assertTrue("not while something is recorded", lent.isLent)
        sealed.session.stop()
        sealed.end()
        // The choice has to go first, and on the disk
        own.logIn(PASSWORD)
        assertFalse(lent.isLent)
        assertNull(PreferencesHelper.getRecordingDirectoryUri(context))
        own.restart()
        own.logIn(PASSWORD)
        assertNull("also after a crash", PreferencesHelper.getRecordingDirectoryUri(context))
    }

    /** The file system keeps the second at which a file was made, and nothing can change that. */
    @Test
    fun afterALoginNoFileTellsWhenItWasRecorded() {
        encrypt()
        val server = files()
        logOut()
        run("${server.url}/a.mp3", "").end()
        val first = folder.listFiles()!!.single { it.name != "public" }
        fun number(file: File) = Os.stat(file.path).st_ino
        fun changed(file: File) = Os.stat(file.path).st_ctime
        Thread.sleep(2_100)
        run("${server.url}/a.ogg", "").end()
        val files = folder.listFiles()!!.filter { it.name != "public" }
        assertTrue("the end of each is not noted", files.maxOf(::changed) - files.minOf(::changed) <= 1)
        val before = files.associateWith(::number)
        val content = files.associateWith { it.readBytes().toList() }
        val rest = File(folder, "2".repeat(32) + SealedFile.UNFINISHED).apply { writeText("half a copy") }
        LibraryLock.afterStep = { if (it == "recording copied") throw IllegalStateException("The app has ended") }
        own.logIn(PASSWORD)
        LibraryLock.afterStep = {}
        assertFalse(rest.exists())
        assertEquals(before, files.associateWith(::number))
        own.logIn(PASSWORD)
        val after = files.associateWith(::number)
        for (file in files) {
            assertFalse("a new file", before[file] == after[file])
            assertEquals(content[file], file.readBytes().toList())
            assertEquals(1_577_836_800_000L, file.lastModified())
        }
        assertEquals(3, folder.list()!!.size)
        logOut()
        own.logIn(PASSWORD)
        assertEquals("only once", after, files.associateWith(::number))
        assertTrue(first in files)
        assertArrayEquals(listOf("/a.mp3", "/a.ogg").map { asset(it)!!.toList() }.toTypedArray(), sealed().sortedBy { it.sealed!!.format }.map { bytes(it).toList() }.toTypedArray())
    }

    @Test
    fun aRecordingThatIsDeletedWhileItIsCopiedStaysAway() {
        encrypt()
        run("${files().url}/a.mp3").end()
        logOut()
        val file = folder.listFiles()!!.single { it.name != "public" }
        LibraryLock.afterStep = { if (it == "recording copied") SealedRecordings.delete(file) }
        own.logIn(PASSWORD)
        LibraryLock.afterStep = {}
        assertEquals(listOf("public"), folder.list()!!.toList())
    }

    /** The old recordings must neither be readable nor get lost, because the old library can come back. */
    @Test
    fun aNewLibraryHasOtherKeysAndNeverMakesOrdinaryFiles() {
        encrypt()
        val server = files()
        run("${server.url}/a.mp3").end()
        logOut()
        LibraryLock.startNew(context, OTHER.toCharArray())
        assertNull(RecordingKeys.publicKey(context))
        assertTrue(folder.isDirectory)
        own.restart()
        own.logIn(OTHER)
        SealedRecordings.list(context).let { assertEquals(0 to 1, it.recordings.size to it.others) }
        run("${server.url}/a.ogg").end()
        SealedRecordings.list(context).let { assertEquals(1 to 1, it.recordings.size to it.others) }
        assertEquals(0, ordinary().size)
    }

    @Test
    fun nothingIsChangedWhileSomethingIsRecorded() {
        val server = live { if (it == 0) noise(100_000) else null }
        fun refused(work: () -> Unit) = assertEquals(Refusal.RECORDING, runCatching(work).exceptionOrNull().let { (it as RefusedException).why })
        val plain = run("${server.url}/live")
        assertTrue(plain.hasStarted.await(20, TimeUnit.SECONDS))
        refused { own.setEncrypted(PASSWORD, true) }
        plain.session.stop()
        plain.end()
        encrypt()
        val again = live { if (it == 0) noise(100_000) else null }
        val sealed = run("${again.url}/live")
        assertTrue(sealed.hasStarted.await(20, TimeUnit.SECONDS))
        refused { own.setEncrypted(PASSWORD, false) }
        refused { own.changePassword(PASSWORD, OTHER) }
        refused { LibraryLock.startNew(context, OTHER.toCharArray()) }
        sealed.session.stop()
        sealed.end()
        own.changePassword(PASSWORD, OTHER)
    }

    // ===== Moving =====

    private fun ordinaryFile(name: String, data: ByteArray): KeptRecording {
        val file = RecordingStorage(context).create(name, "mp3", segmented = false)
        file.stream.use { it.write(data) }
        file.keep()
        return ordinary().single { it.fileName == "$name.mp3" }
    }

    @Test
    fun ordinaryFilesAreMovedIn() {
        val first = noise(300_000, 1)
        val second = noise(65_515 * 2, 2)
        ordinaryFile("Radio_Eins_20261224_103311", first)
        ordinaryFile("Zwei_20261225_103311", second)
        encrypt()
        assertFalse(RecordingMove.wasAsked())
        RecordingMove.setAsked()
        assertTrue(RecordingMove.wasAsked())
        assertEquals(2, ordinary().size)
        assertEquals(0, RecordingMove.moveIn(context, ordinary()))
        assertEquals(0, ordinary().size)
        val all = SavedRecordings.list(context).filter { it.uri !in before }
        assertEquals(listOf("Zwei", "Radio Eins"), all.map { it.title })
        assertArrayEquals(second, bytes(all[0]))
        assertArrayEquals(first, bytes(all[1]))
        assertFalse(File(folder, "moving").exists())
    }

    /** One recording is there exactly once after the next login, wherever the app has died. */
    @Test
    fun aMoveThatWasInterruptedLosesNothing() {
        val data = noise(300_000)
        encrypt()
        for (step in listOf("recording sealed", "recording moved")) {
            val recording = ordinaryFile("Eins_20261224_103311", data)
            LibraryLock.afterStep = { if (it == step) throw IllegalStateException("The app has ended") }
            RecordingMove.moveIn(context, listOf(recording))
            LibraryLock.afterStep = {}
            assertTrue(step, File(folder, "moving").exists())
            assertEquals("$step: shown once", 1, SavedRecordings.list(context).count { it.uri !in before })
            logOut()
            own.logIn(PASSWORD)
            assertFalse(step, File(folder, "moving").exists())
            assertEquals(step, 0, ordinary().size)
            assertArrayEquals(step, data, bytes(sealed().single()))
            SavedRecordings.delete(context, sealed().single())
        }
        // In the middle of the first copy
        val recording = ordinaryFile("Eins_20261224_103311", data)
        val meta = SealedRecordings.metaOf("Eins", "", "mp3", false, 1).put("from", recording.uri.toString())
        SealedRecordings.begin(context, RecordingKeys.publicKey(context)!!, meta, isRecording = false).let {
            it.writer.write(data, 0, 200_000)
            it.close(keeps = true)
        }
        File(folder, "moving").createNewFile()
        assertEquals(listOf(recording.uri), SavedRecordings.list(context).map { it.uri } - before)
        logOut()
        own.logIn(PASSWORD)
        assertEquals(0, sealed().size)
        assertArrayEquals(data, bytes(ordinary().single()))
    }

    /** Before Android 10 it gets the address that the recording had before it was moved in. Here the folder does the same. */
    @Test
    fun aCopyThatTheUserSavesStaysAfterAMoveThatFailedInPart() = LentFolder(context).use { lent ->
        val name = "Eins_20261229_101112.mp3"
        val other = "Zwei_20261229_101112.mp3"
        lent.fill("$name,$other")
        encrypt()
        for (hasRow in listOf(true, false)) {
            val found = ordinary()
            val lost = found.single { it.fileName == other }.run { copy(uri = Uri.parse("$uri.gone")) }
            assertEquals(1, RecordingMove.moveIn(context, if (hasRow) found.filter { it.fileName == name } + lost else listOf(lost)))
            assertTrue(File(folder, "moving").exists())
            lent.fill("$name,$other")
            assertEquals("both are shown", 2, SavedRecordings.list(context).count { it.fileName == name })
            logOut()
            own.logIn(PASSWORD)
            assertEquals(listOf(name, other), lent.names())
            assertEquals(1, sealed().size)
            assertFalse(File(folder, "moving").exists())
            // As one of an earlier move
            LibraryRows.delete(RadioDatabase.getDatabase(context).openHelper.writableDatabase, "recording_moved/")
        }
    }

    @Test
    fun aCopyOutsideIsTheSameAndCanGoAgain() {
        encrypt()
        run("${files().url}/a.mp3").end()
        val recording = sealed().single()
        val reader = SealedRecordings.open(context, recording.sealed!!.file)
        logOut()
        assertEquals(RecordingStorage.MUSIC_FOLDER, RecordingMove.saveAsFile(context, recording, reader))
        own.logIn(PASSWORD)
        val outside = ordinary().single()
        assertArrayEquals(asset("/a.mp3"), bytes(outside))
        assertEquals(recording.fileName, outside.fileName)
        assertEquals("both are shown", 2, SavedRecordings.list(context).count { it.uri !in before })
        assertEquals(0, RecordingMove.moveIn(context, listOf(outside)))
        assertEquals(0, ordinary().size)
        assertEquals("not twice", 1, sealed().size)
    }

    @Test
    fun halfACopyOutsideIsDeletedAtTheNextStart() {
        encrypt()
        val file = RecordingStorage(context, isExport = true).create("Eins_20261224_103311", "mp3", segmented = false) as ExportFile
        file.stream.use { it.write(noise(100_000)) }
        // What the process knows of its own files
        val field = UnfinishedRecordings::class.java.getDeclaredField("ownMedia").apply { isAccessible = true }
        (field.get(UnfinishedRecordings) as MutableCollection<*>).clear()
        UnfinishedRecordings.finishAll(context)
        assertNull(runCatching { context.contentResolver.openInputStream(file.uri)?.close() }.getOrNull())
        assertEquals(0, ordinary().size)
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        const val OTHER = "noch ein Test"
    }
}
