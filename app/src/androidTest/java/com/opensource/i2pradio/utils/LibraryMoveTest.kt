package com.opensource.i2pradio.utils

import android.content.Context
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.BrowseHistory
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.recording.LentFolder
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.util.OwnPictures
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Pictures, the proxy and other settings move into an encrypted library and out of it again, and none of it is ever lost or in both places for long. */
class LibraryMoveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)
    private val rule = PreferencesHelper.getForceFlags(context)
    private val prefs = context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE)
    private val folder = File(context.filesDir, "imported_covers")
    private lateinit var lent: LentFolder

    @Before
    fun setUp() {
        own.begin()
        lent = LentFolder(context)
        own.restart()
        own.add(*NAMES)
    }

    @After
    fun tearDown() {
        own.end()
        lent.close()
        PreferencesHelper.setForceFlags(context, rule)
    }

    private val pictures = mapOf(NAMES[0] to ByteArray(1_300_000) { (it * 31 / 7).toByte() }, NAMES[1] to "small picture".toByteArray())

    /** Everything that hangs on the library. [NAMES] 0 and 2 have the same picture, and the history has the second one. */
    private fun fill() = runBlocking {
        val dao = RadioDatabase.getDatabase(context).radioDao()
        val uris = pictures.mapValues { OwnPictures.save(context, it.value, "png") }
        for (station in dao.getAllStationsSync()) dao.updateStation(station.copy(coverArtUri = uris[if (station.name == NAMES[2]) NAMES[0] else station.name]))
        dao.insertBrowseHistory(BrowseHistory(radioBrowserUuid = "uuid", stationName = "Seen", streamUrl = "http://seen.example", coverArtUri = uris[NAMES[1]]))
        assertTrue(PreferencesHelper.setCustomProxy(context, PROXY))
        PreferencesHelper.setLibraryView(context, VIEW)
        PreferencesHelper.setPinnedPlaces(context, setOf("CH"))
        PreferencesHelper.setWaitingLogos(context, setOf("http://logo.example/a.png"))
        PreferencesHelper.setRecordingDirectoryUri(context, lent.uri.toString())
        prefs.edit().putLong("bandwidth_usage_total", 12_345).putLong("bandwidth_usage_session", 45).commit()
        Unit
    }

    private fun isFilled(step: String) = runBlocking {
        val dao = RadioDatabase.getDatabase(context).radioDao()
        fun picture(uri: String?) = OwnPictures.open(context, uri!!)?.use { it.readBytes() }
        for (station in dao.getAllStationsSync()) assertArrayEquals("$step: ${station.name}", pictures[if (station.name == NAMES[2]) NAMES[0] else station.name], picture(station.coverArtUri))
        assertArrayEquals(step, pictures[NAMES[1]], picture(dao.getBrowseHistory().single().coverArtUri))
        assertEquals(step, PROXY, PreferencesHelper.getCustomProxy(context))
        assertEquals(step, VIEW, PreferencesHelper.getLibraryView(context))
        assertEquals(step, setOf("CH"), PreferencesHelper.getPinnedPlaces(context))
        assertEquals(step, setOf("http://logo.example/a.png"), PreferencesHelper.getWaitingLogos(context))
        assertEquals(step, lent.uri.toString(), PreferencesHelper.getRecordingDirectoryUri(context))
        assertEquals(step, 12_345, PreferencesHelper.getTotalBandwidthUsage(context))
    }

    private fun plainKeys() = prefs.all.keys.filter { key -> HiddenGroup.entries.any { key in it.keys } }

    /** What somebody with the files of the app sees beside an encrypted library. */
    private fun nothingIsBeside(step: String) {
        assertEquals(step, emptyList<String>(), plainKeys())
        assertFalse(step, PasswordEncryptionUtil.mayHaveCustomProxyPassword(context))
        assertFalse("$step: that there were pictures", folder.exists())
        assertFalse(step, File(context.cacheDir, "image_cache").exists())
    }

    private fun noRows(step: String) {
        Thread.sleep(500)
        val db = RadioDatabase.getDatabase(context).openHelper.writableDatabase
        for (table in listOf("pictures", "hidden_values")) assertEquals("$step: $table", 0, db.query("SELECT * FROM $table").use { it.count })
    }

    private fun rows() = LibraryRows.all(RadioDatabase.getDatabase(context).openHelper.writableDatabase, "settings/")

    @Test
    fun everythingMovesInAndOutAgain() {
        fill()
        own.setPassword(OLD)
        assertEquals("Without encryption nothing is hidden", 2, folder.list()!!.size)
        noRows("plain")
        File(context.cacheDir, "image_cache").apply { mkdirs() }.resolve("logo").writeText("a logo")
        own.setEncrypted(OLD, true)
        nothingIsBeside("encrypted")
        own.restart()
        own.logIn(OLD)
        isFilled("encrypted")
        nothingIsBeside("after the login")
        own.changePassword(OLD, NEW)
        nothingIsBeside("changed")
        own.restart()
        own.logIn(NEW)
        isFilled("changed")
        own.setEncrypted(NEW, false)
        own.restart()
        isFilled("plain again")
        assertEquals(2, folder.list()!!.size)
        noRows("plain again")
    }

    /** Android gives a folder back when its app goes, for example. Every recording would fail there, once they are ordinary files again. */
    @Test
    fun aFolderThatIsNotLentAnyMoreDoesNotComeBack() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        lent.close()
        own.setEncrypted(OLD, false)
        assertNull(PreferencesHelper.getRecordingDirectoryUri(context))
        assertEquals("the rest does", VIEW, PreferencesHelper.getLibraryView(context))
    }

    /** The rows go while somebody reads them, one part after the other. */
    @Test
    fun aPictureThatIsMovedOutIsNeverReadByHalf() {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        val bytes = pictures.getValue(NAMES[0])
        val uri = OwnPictures.save(context, bytes, "png")
        File(folder.apply { mkdirs() }, OwnPictures.nameOf(uri)!!).writeBytes(bytes)
        val db = RadioDatabase.getDatabase(context).openHelper.writableDatabase
        for (part in listOf(1, 0)) {
            db.execSQL("DELETE FROM pictures WHERE part = $part")
            assertArrayEquals(bytes, OwnPictures.open(context, uri)!!.use { it.readBytes() })
        }
    }

    @Test
    fun noInterruptionOfAnyChangeLosesAnything() {
        fill()
        own.setPassword(OLD)
        fun survives(before: Pair<String, Boolean>, after: Pair<String, Boolean>, needed: List<String>, change: () -> Unit) {
            val moments = own.moments(change)
            assertTrue("${moments.map { it.name }}", moments.map { it.name }.containsAll(needed))
            val valid = moments.indexOfFirst { it.name == "announced" }
            moments.forEachIndexed { i, moment ->
                moment.comeBack()
                val step = "${moment.name} on the way to $after"
                val (password, isEncrypted) = if (i >= valid) after else before
                assertEquals(step, isEncrypted, LibraryLock.isEncrypted(context))
                // Without a login: what was on its way out is not left for whoever has the phone
                if (isEncrypted && !after.second) nothingIsBeside("$step, still locked")
                assertFalse(step, File(context.noBackupFilesDir, "moving_out").exists())
                own.logIn(password)
                isFilled(step)
                if (isEncrypted) nothingIsBeside(step) else noRows(step)
                // Whatever was moved has to stand the next start too
                own.restart()
                own.logIn(password)
                isFilled("$step, later")
            }
        }
        survives(OLD to false, OLD to true, listOf("settings written", "plain settings gone", "pictures written", "pictures pointed to", "picture files gone", "key prepared")) { own.setEncrypted(OLD, true) }
        survives(OLD to true, NEW to true, listOf("key prepared", "key file settled")) { own.changePassword(OLD, NEW) }
        survives(NEW to true, NEW to false, listOf("pictures out", "settings out", "pictures pointed out", "rows gone")) { own.setEncrypted(NEW, false) }
    }

    /** Versions up to 1.9.1 left all of it beside an encrypted library. */
    private fun asBeforeTheUpdate() {
        fill()
        own.setPassword(OLD)
        val beside = own.Beside()
        val before = runBlocking { RadioDatabase.getDatabase(context).radioDao().run { getAllStationsSync() to getBrowseHistory() } }
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        runBlocking { RadioDatabase.getDatabase(context).radioDao().run { before.first.forEach { updateStation(it) }; before.second.forEach { insertBrowseHistory(it) } } }
        RadioDatabase.getDatabase(context).openHelper.writableDatabase.run {
            execSQL("DELETE FROM pictures")
            execSQL("DELETE FROM hidden_values")
        }
        own.close()
        LibraryLock.forgetEverything()
        beside.comeBack()
        own.restart()
    }

    @Test
    fun theFirstLoginAfterTheUpdateMovesEverythingWhereverItIsCutOff() {
        asBeforeTheUpdate()
        assertEquals("Not moved yet, so it still counts", PROXY, PreferencesHelper.getCustomProxy(context))
        val moments = own.moments { own.logIn(OLD) }
        assertTrue("${moments.map { it.name }}", moments.size >= 7)
        for (moment in moments) {
            moment.comeBack()
            own.logIn(OLD)
            isFilled(moment.name)
            nothingIsBeside(moment.name)
        }
    }

    @Test
    fun theLibraryIsLeftWhileItMovesIn() {
        asBeforeTheUpdate()
        for (step in listOf("settings written", "plain settings gone", "pictures written", "pictures pointed to")) {
            LibraryLock.afterStep = { if (it == step) LibraryLock.lock(context) }
            own.logIn(OLD)
            assertTrue(step, RadioDatabase.isLocked(context))
            LibraryLock.afterStep = {}
        }
        own.restart()
        own.logIn(OLD)
        isFilled("in the end")
        nothingIsBeside("in the end")
    }

    @Test
    fun nothingHiddenIsKnownWhileItIsLocked() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        PreferencesHelper.setForceFlags(context, AppRule.PROXY.flags)
        fun isClosed() {
            assertEquals("", PreferencesHelper.getCustomProxyHost(context))
            assertTrue(StreamRouteInputs.decideApi(context, "https://example.com") is StreamRoute.Blocked)
            assertTrue("No logo before somebody can tell", FirstLogos.wait(context, "http://any.example/logo.png"))
            assertNull(PreferencesHelper.getRecordingDirectoryUri(context))
            assertEquals(LibraryView(), PreferencesHelper.getLibraryView(context))
        }
        isClosed()
        assertFalse("Nothing can be stored", PreferencesHelper.setCustomProxy(context, PROXY.copy(host = "other")))
        PreferencesHelper.setPinnedPlaces(context, setOf("FR"))
        // The app was left before the login was over
        val late = LibraryLock.unlock(context, OLD.toCharArray())
        LibraryLock.lock(context)
        assertFalse(LibraryLock.publish(context, late))
        isClosed()
        own.logIn(OLD)
        isFilled("open")
        assertFalse(FirstLogos.wait(context, "http://any.example/logo.png"))
        assertTrue(StreamRouteInputs.decideApi(context, "https://example.com") is StreamRoute.Proxied)
        LibraryLock.lock(context)
        isClosed()
    }

    @Test
    fun aStationThatGoesOnKeepsItsProxy() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        HiddenSettings.hold(this)
        LibraryLock.lock(context)
        assertEquals(PROXY, PreferencesHelper.getCustomProxy(context))
        assertEquals(setOf("DE", "US"), PreferencesHelper.getPinnedPlaces(context))
        HiddenSettings.release(this)
        assertEquals("", PreferencesHelper.getCustomProxyHost(context))
    }

    @Test
    fun whatIsChangedOrRemovedStaysSo() {
        asBeforeTheUpdate()
        own.logIn(OLD)
        val other = ProxySettings("other.example", 1, "SOCKS5", "", "", "NONE", 5)
        assertTrue(PreferencesHelper.setCustomProxy(context, other))
        PreferencesHelper.setLibraryView(context, LibraryView())
        PreferencesHelper.setWaitingLogos(context, emptySet())
        PreferencesHelper.setRecordingDirectoryUri(context, null)
        assertTrue(HiddenSettings.store(context))
        // As if the app had ended before the old ones were deleted
        prefs.edit().putString("custom_proxy_host", "old.example").putStringSet("waiting_logos", setOf("old")).putString("recording_directory_uri", "old").commit()
        fun isNew() {
            assertEquals(other, PreferencesHelper.getCustomProxy(context))
            assertEquals(LibraryView(), PreferencesHelper.getLibraryView(context))
            assertEquals(emptySet<String>(), PreferencesHelper.getWaitingLogos(context))
            assertNull(PreferencesHelper.getRecordingDirectoryUri(context))
        }
        own.restart()
        own.logIn(OLD)
        isNew()
        nothingIsBeside("moved")

        // Turned off, and the app ends before the library is rid of its rows. Then something is changed, and it is turned on again.
        val moment = own.moments { own.setEncrypted(OLD, false) }.single { it.name == "settled" }
        moment.comeBack()
        assertTrue(PreferencesHelper.setCustomProxy(context, PROXY))
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        assertEquals("The newer one counts", PROXY, PreferencesHelper.getCustomProxy(context))
    }

    @Test
    fun aFailedTurningOffLeavesNothingOpen() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        for (step in listOf("pictures out", "settings out", "copied", "named")) {
            own.restart()
            LibraryLock.afterStep = { if (it == step) throw java.io.IOException("Full") }
            val refused = runCatching { own.setEncrypted(OLD, false) }.exceptionOrNull()
            LibraryLock.afterStep = {}
            assertTrue("$step: $refused", refused is RefusedException)
            assertTrue(LibraryLock.isEncrypted(context))
            nothingIsBeside(step)
        }
        own.restart()
        own.logIn(OLD)
        isFilled("still encrypted")
    }

    /** Nobody may be left without a proxy because the phone did not answer once. */
    @Test
    fun aPasswordThatCannotBeReadStaysWhereItIs() {
        asBeforeTheUpdate()
        val file = context.getSharedPreferences(OldSettings.PROXY, Context.MODE_PRIVATE)
        val whole = file.all
        file.edit().clear().putString("a damaged file", "has no keysets").commit()
        fun restart() {
            forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
            own.restart()
        }
        restart()
        own.logIn(OLD)
        assertEquals("Only the password stays outside", emptyList<String>(), plainKeys())
        assertTrue(HiddenGroup.PROXY.row in rows())
        assertEquals(PROXY.host, PreferencesHelper.getCustomProxy(context).host)
        assertTrue(HiddenGroup.VIEW.row in rows())
        assertNull(PreferencesHelper.getCustomProxyPasswordOrNull(context))
        // The rest of the proxy is changed meanwhile
        assertTrue(PreferencesHelper.setCustomProxy(context, PROXY.copy(port = 99, password = ""), keepsPassword = true))
        assertFalse(prefs.contains("custom_proxy_host"))
        assertNull(PreferencesHelper.getCustomProxyPasswordOrNull(context))

        file.edit().clear().apply { whole.forEach { (key, value) -> putString(key, value as String) } }.commit()
        restart()
        own.logIn(OLD)
        assertEquals(PROXY.copy(port = 99), PreferencesHelper.getCustomProxy(context))
        nothingIsBeside("readable again")
    }

    /** Whoever leaves the app waits for the end of a transaction, so another app must not be able to hold it up. */
    @Test
    fun aSlowPictureOfAnotherAppDoesNotHoldUpTheLibrary() {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        val library = RadioDatabase.getDatabase(context)
        val bytes = ByteArray(9_000_000) { (it * 7).toByte() }
        var wasBusy = false
        val slow = object : java.io.InputStream() {
            private var at = 0
            override fun read() = throw UnsupportedOperationException()
            override fun read(to: ByteArray, off: Int, len: Int): Int {
                if (at < 8 * 1024 * 1024 && library.openHelper.writableDatabase.inTransaction()) wasBusy = true
                val count = minOf(len, bytes.size - at)
                if (count == 0) return -1
                bytes.copyInto(to, off, at, at + count)
                at += count
                return count
            }
        }
        val db = library.openHelper.writableDatabase
        OwnPictures.write(db, "slow", LibraryMove.readAhead(slow))
        assertFalse(wasBusy)
        val copy = java.io.ByteArrayOutputStream()
        OwnPictures.read(db, "slow") { copy.write(it) }
        assertArrayEquals(bytes, copy.toByteArray())
    }

    /** The key is lost for good, and the library has the password. Without this nobody could ever turn the encryption off. */
    @Test
    fun theEncryptionCanBeTurnedOffAfterThePhoneHasLostTheKeyOfTheOldPasswords() {
        fill()
        own.setPassword(OLD)
        val file = context.getSharedPreferences(OldSettings.PROXY, Context.MODE_PRIVATE)
        fun damage() {
            file.edit().clear().putString("a damaged file", "has no keysets").commit()
            forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
        }
        try {
            for (proxy in listOf(PROXY, PROXY.copy(username = "", password = ""))) {
                own.setEncrypted(OLD, true)
                own.restart()
                own.logIn(OLD)
                assertTrue(PreferencesHelper.setCustomProxy(context, proxy))
                assertTrue(HiddenSettings.store(context))
                damage()
                own.restart()
                own.setEncrypted(OLD, false)
                forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
                own.restart()
                assertEquals(proxy, PreferencesHelper.getCustomProxy(context))
                own.names()
                prefs.getString("proxy_passwords_file", null)?.let { context.deleteSharedPreferences(it) }
                prefs.edit().remove("proxy_passwords_file").commit()
                file.edit().clear().commit()
                forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
            }
        } finally {
            prefs.getString("proxy_passwords_file", null)?.let { context.deleteSharedPreferences(it) }
            prefs.edit().remove("proxy_passwords_file").commit()
        }
    }

    @Test
    fun aPictureThatCannotBeWrittenHoldsUpNothingElse() = runBlocking {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        LibraryLock.lock(context)
        val bad = OwnPictures.save(context, ByteArray(9) { 1 }, "bad")
        val good = OwnPictures.save(context, ByteArray(9) { 2 }, "png")
        fun trigger(sql: String) = RadioDatabase.getDatabase(context).openHelper.writableDatabase.execSQL(sql)
        fun picture(uri: String) = OwnPictures.open(context, uri)?.use { it.readBytes() }
        LibraryLock.publish(context, LibraryLock.unlock(context, OLD.toCharArray()).also {
            it.database!!.openHelper.writableDatabase.execSQL("CREATE TRIGGER full BEFORE INSERT ON pictures WHEN NEW.id LIKE '%.bad' BEGIN SELECT RAISE(ABORT, 'full'); END")
        })
        LibraryLock.tidying?.join()
        val repository = com.opensource.i2pradio.data.RadioRepository(context)
        val first = repository.getAllStationsSync().first()
        repository.updateStation(first.copy(genre = "Jazz"))
        assertEquals("another station is saved", "Jazz", repository.getStationById(first.id)!!.genre)
        assertTrue(OwnPictures.isStored(context, good))
        trigger("DROP TRIGGER full")
        LibraryLock.lock(context)
        own.logIn(OLD)
        assertArrayEquals("the next login tries again", ByteArray(9) { 1 }, picture(bad))
        assertTrue(OwnPictures.isStored(context, bad))

        trigger("CREATE TRIGGER full BEFORE INSERT ON pictures WHEN NEW.id LIKE '%.bad' BEGIN SELECT RAISE(ABORT, 'full'); END")
        assertTrue("told at once", runCatching { OwnPictures.save(context, ByteArray(9), "bad") }.isFailure)
        assertFalse(OwnPictures.isStored(context, OwnPictures.hiddenUri("gone.bad")))
        trigger("DROP TRIGGER full")
    }

    /** The rest of the form counts. */
    @Test
    fun aStationIsSavedWithoutAPictureThatCannotBeWritten() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        LibraryLock.lock(context)
        val bad = OwnPictures.save(context, ByteArray(9) { 1 }, "bad")
        LibraryLock.publish(context, LibraryLock.unlock(context, OLD.toCharArray()).also {
            it.database!!.openHelper.writableDatabase.execSQL("CREATE TRIGGER full BEFORE INSERT ON pictures WHEN NEW.id LIKE '%.bad' BEGIN SELECT RAISE(ABORT, 'full'); END")
        })
        runBlocking { LibraryLock.tidying?.join() }
        val station = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.first()
        val saved = java.util.concurrent.LinkedBlockingQueue<com.opensource.i2pradio.data.RadioStation>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            com.opensource.i2pradio.ui.library.EditorModel(context.applicationContext as android.app.Application).run {
                open(context.resources, station)
                change(form!!.copy(name = "Another name", cover = bad))
                save(context.resources, onGone = {}) { saved += it }
            }
        }
        val now = saved.poll(20, java.util.concurrent.TimeUnit.SECONDS)!!
        assertEquals("Another name" to station.coverArtUri, now.name to now.coverArtUri)
        assertEquals(now.coverArtUri, runBlocking { RadioDatabase.getDatabase(context).radioDao().getStationById(station.id) }!!.coverArtUri)
        RadioDatabase.getDatabase(context).openHelper.writableDatabase.execSQL("DROP TRIGGER full")
    }

    /** The app can be ended before the next login, and then it has to say so. */
    @Test
    fun aPictureThatIsStillCopiedLeavesAMarkUntilItIsSaved() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        val mark = File(context.noBackupFilesDir, "change_waits")
        assertFalse(mark.exists())
        val station = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.first()
        // Nothing can be read from it before somebody writes
        val slow = File(context.cacheDir, "slow.png").also { it.delete(); android.system.Os.mkfifo(it.path, 384) }
        val saved = java.util.concurrent.LinkedBlockingQueue<com.opensource.i2pradio.data.RadioStation>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                com.opensource.i2pradio.ui.library.EditorModel(context.applicationContext as android.app.Application).run {
                    open(context.resources, station)
                    useImage(Uri.fromFile(slow))
                    save(context.resources, onGone = {}) { saved += it }
                }
            }
            assertEquals(station.coverArtUri, saved.poll(20, java.util.concurrent.TimeUnit.SECONDS)!!.coverArtUri)
            fun waitForMark(isThere: Boolean) {
                val end = System.nanoTime() + 10_000_000_000
                while (mark.exists() != isThere) { assertTrue(System.nanoTime() < end); Thread.sleep(50) }
            }
            waitForMark(true)
            LibraryLock.lock(context)
            slow.writeBytes(ByteArray(9) { 1 })
            Thread.sleep(1000)
            assertTrue(mark.exists())
            assertEquals(0L, mark.length())
            own.logIn(OLD)
            val now = saved.poll(20, java.util.concurrent.TimeUnit.SECONDS)!!
            assertArrayEquals(ByteArray(9) { 1 }, OwnPictures.open(context, now.coverArtUri!!)?.use { it.readBytes() })
            waitForMark(false)
        } finally {
            slow.delete()
        }
    }

    @Test
    fun thePictureOfAStationThatCanBeTakenBackStays() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        val station = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.first { it.name == NAMES[1] }
        RadioDatabase.getDatabase(context).openHelper.writableDatabase.execSQL("DELETE FROM browse_history")
        val test = InstrumentationRegistry.getInstrumentation()
        lateinit var model: com.opensource.i2pradio.ui.library.LibraryModel
        test.runOnMainSync {
            model = com.opensource.i2pradio.ui.library.LibraryModel(context.applicationContext as android.app.Application)
            model.opened()
        }
        fun names() = own.names()
        test.runOnMainSync { model.delete(station) }
        val end = System.nanoTime() + 10_000_000_000
        while (NAMES[1] in names()) { assertTrue(System.nanoTime() < end); Thread.sleep(50) }
        forget(LibraryMove, "hasSwept" to false)
        LibraryLock.lock(context)
        own.logIn(OLD)
        assertArrayEquals(pictures[NAMES[1]], OwnPictures.open(context, station.coverArtUri!!)?.use { it.readBytes() })
    }

    /** The library that comes back may need them. */
    @Test
    fun lentFilesAreKeptWhileAnotherLibraryMayComeBack() {
        val uri = Uri.parse("content://com.opensource.i2pradio.test.lent/picture")
        val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        InstrumentationRegistry.getInstrumentation().context.grantUriPermission(context.packageName, uri, flags or android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        context.contentResolver.takePersistableUriPermission(uri, flags)
        fun isLent() = context.contentResolver.persistedUriPermissions.any { it.uri == uri }
        assertTrue(isLent())
        own.setPassword(OLD)
        val leftover = File(own.file.path + Leftovers.REKEYED).apply { writeText("a copy that nothing opens") }
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        assertTrue(isLent())
        assertTrue(leftover.delete())
        own.restart()
        own.logIn(OLD)
        assertFalse(isLent())
    }

    @Test
    fun picturesOfOldVersionsAndOfOpenFormsAreFound() = runBlocking {
        fill()
        val lent = Uri.fromFile(File(context.cacheDir, "lent.png").apply { writeBytes(ByteArray(9) { 7 }) })
        val dao = RadioDatabase.getDatabase(context).radioDao()
        val before = dao.getAllStationsSync().associateBy { it.name }
        // Neither the app's nor in reach: it stays as it is
        dao.updateStation(before.getValue(NAMES[2]).copy(coverArtUri = "content://com.example.gone/picture"))
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        val open = RadioDatabase.getDatabase(context).radioDao()
        assertEquals("content://com.example.gone/picture", open.getStationById(before.getValue(NAMES[2]).id)!!.coverArtUri)
        // A form that was opened before the picture moved
        val old = before.getValue(NAMES[0])
        open.updateStation(old)
        assertArrayEquals(pictures[NAMES[0]], OwnPictures.open(context, old.coverArtUri!!)!!.use { it.readBytes() })
        own.restart()
        own.logIn(OLD)
        assertTrue(OwnPictures.isHidden(RadioDatabase.getDatabase(context).radioDao().getStationById(old.id)!!.coverArtUri))
        assertTrue(File(lent.path!!).delete())
    }

    @Test
    fun picturesOfNobodyGoUnlessAnotherLibraryMayComeBack() {
        fill()
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        own.logIn(OLD)
        fun ids() = OwnPictures.ids(RadioDatabase.getDatabase(context).openHelper.writableDatabase)
        val unsaved = OwnPictures.nameOf(OwnPictures.save(context, ByteArray(5), "png"))!!
        assertTrue(unsaved in ids())
        val leftover = File(own.file.path + Leftovers.REKEYED).apply { writeText("a copy that nothing opens") }
        own.restart()
        own.logIn(OLD)
        assertTrue(unsaved in ids())
        assertTrue(leftover.delete())
        own.restart()
        own.logIn(OLD)
        assertEquals(2, ids().size)
        isFilled("the others stay")
    }

    /** Whoever chooses a picture leaves the app, which locks the library. */
    @Test
    fun aPictureThatIsChosenWhileItIsLockedComesAfterTheLogin() {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        val uri = OwnPictures.save(context, ByteArray(700_000) { it.toByte() }, "jpg")
        assertFalse(folder.exists() && folder.list()!!.isNotEmpty())
        own.logIn(OLD)
        runBlocking { RadioDatabase.getDatabase(context).radioDao().run { updateStation(getAllStationsSync().first().copy(coverArtUri = uri)) } }
        own.restart()
        own.logIn(OLD)
        assertEquals(700_000, OwnPictures.open(context, uri)!!.use { it.readBytes() }.size)
    }

    /** The same with a folder. The library is left before the picker answers. */
    @Test
    fun aFolderThatIsChosenWhileItIsLockedComesAfterTheLogin() {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.restart()
        PreferencesHelper.setRecordingDirectoryUri(context, lent.uri.toString())
        assertFalse(prefs.contains("recording_directory_uri"))
        own.logIn(OLD)
        own.restart()
        own.logIn(OLD)
        assertEquals(lent.uri.toString(), PreferencesHelper.getRecordingDirectoryUri(context))
    }

    /** A new key of the library hangs on the copy being complete. */
    @Test
    fun aCopyThatLacksAnythingIsRefused() {
        fun content(change: String?): Any {
            val file = File(context.cacheDir, "compared").apply { delete() }
            CipherFile.load()
            val db = net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(file.path, "", null, null)
            try {
                db.execSQL("CREATE TABLE hidden_values (name TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("CREATE TABLE pictures (id TEXT NOT NULL, part INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(id, part))")
                db.execSQL("INSERT INTO hidden_values VALUES ('a', 'key')")
                db.execSQL("INSERT INTO pictures VALUES ('p', 0, x'010203')")
                change?.let { db.execSQL(it) }
                return CipherFile::class.java.getDeclaredMethod("contentOf", net.zetetic.database.sqlcipher.SQLiteDatabase::class.java).apply { isAccessible = true }.invoke(CipherFile, db)!!
            } finally {
                db.close()
                LibraryFile.deleteWithJournals(file)
            }
        }
        val whole = content(null)
        assertEquals(whole, content(null))
        for (change in listOf("UPDATE hidden_values SET value = 'kez'", "UPDATE pictures SET bytes = x'0102'", "UPDATE pictures SET part = 1")) assertFalse(change, whole == content(change))
    }

    /** A copy of the Radio Browser directory is only made when that is down, and its dates tell when somebody looked for stations. */
    @Test
    fun theCopyOfTheDirectoryGoesWhenTheLibraryIsLocked() {
        own.setPassword(OLD)
        val files = listOf("radio_browser_catalog.tsv", "radio_browser_catalog.version", "radio_browser_catalog.tsv.gz.tmp").map { File(context.cacheDir, it) }
        fun fill() = files.forEach { it.writeText("x") }
        fun wait() {
            val end = System.nanoTime() + 5_000_000_000
            while (files.any { it.exists() } && System.nanoTime() < end) Thread.sleep(20)
        }
        try {
            fill()
            LibraryLock.lock(context)
            Thread.sleep(500)
            assertTrue("nothing changes without encryption", files.all { it.exists() })
            own.setEncrypted(OLD, true)
            wait()
            assertFalse(files.any { it.exists() })
            own.restart()
            own.logIn(OLD)
            fill()
            Thread.sleep(500)
            assertTrue("it is of use while the library is open", files.all { it.exists() })
            LibraryLock.lock(context)
            wait()
            assertFalse(files.any { it.exists() })
            fill()
            own.restart()
            wait()
            assertFalse("left by a crash", files.any { it.exists() })
        } finally {
            files.forEach { it.delete() }
        }
    }

    /** The Keystore did not answer for a while, and the user has begun a new store for the passwords. The old one can be read again now. */
    @Test
    fun thePasswordInAReplacedFileGoesToo() {
        fill()
        own.setPassword(OLD)
        val station = PasswordEncryptionUtil.encryptPassword(context, "of a station")
        val file = context.getSharedPreferences(OldSettings.PROXY, Context.MODE_PRIVATE)
        val whole = file.all
        fun forgetFile() = forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
        try {
            file.edit().clear().putString("a damaged file", "has no keysets").commit()
            forgetFile()
            assertTrue(PasswordEncryptionUtil.replaceUnreadable(context))
            assertTrue(PreferencesHelper.setCustomProxy(context, PROXY.copy(password = "new")))
            own.setEncrypted(OLD, true)
            // Not readable yet: it stays
            own.restart()
            own.logIn(OLD)
            file.edit().clear().apply { whole.forEach { (key, value) -> putString(key, value as String) } }.commit()
            assertTrue(OldSettings.open(context, OldSettings.PROXY)!!.contains("custom_proxy_password"))
            own.restart()
            own.logIn(OLD)
            val old = OldSettings.open(context, OldSettings.PROXY)!!
            assertFalse(old.contains("custom_proxy_password"))
            assertTrue("the only key of old logins", old.contains("db_encryption_key"))
            assertEquals("new", PreferencesHelper.getCustomProxy(context).password)
            prefs.getString("proxy_passwords_file", null)?.let { context.deleteSharedPreferences(it) }
            prefs.edit().remove("proxy_passwords_file").commit()
            forgetFile()
            assertEquals("of a station", PasswordEncryptionUtil.decryptPassword(context, station))
        } finally {
            prefs.getString("proxy_passwords_file", null)?.let { context.deleteSharedPreferences(it) }
            prefs.edit().remove("proxy_passwords_file").commit()
            forgetFile()
        }
    }

    /** SQLCipher must not write parts of the library into plain files while it sorts. */
    @Test
    fun temporaryDataStaysInMemory() {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.logIn(OLD)
        val options = RadioDatabase.getDatabase(context).openHelper.writableDatabase.query("PRAGMA compile_options").use { buildList { while (it.moveToNext()) add(it.getString(0)) } }
        assertTrue("$options", "TEMP_STORE=2" in options)
    }

    private companion object {
        const val OLD = "das alte Kennwort"
        const val NEW = "das neue Kennwort"
        val NAMES = arrayOf("Eins", "Zwei", "Drei")
        val PROXY = ProxySettings("proxy.example", 8118, "SOCKS5", "me", "secret", "BASIC", 44)
        val VIEW = LibraryView(liked = false, genres = setOf("Jazz"), sort = SortOrder.NAME, seed = 77)
    }
}
