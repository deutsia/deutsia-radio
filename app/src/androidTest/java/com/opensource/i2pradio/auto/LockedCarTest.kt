package com.opensource.i2pradio.auto

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.StretchCount
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Android Auto asks for the stations whether somebody has logged in or not. A real media browser at the real service. */
class LockedCarTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val own = OwnLibrary(context)
    private var browser: MediaBrowser? = null

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add(*ALL.toTypedArray())
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, true)
    }

    @After
    fun tearDown() {
        main { browser?.release() }
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        own.end()
    }

    private fun <T> main(what: () -> T): T {
        var value: Result<T>? = null
        test.runOnMainSync { value = runCatching(what) }
        return value!!.getOrThrow()
    }

    private fun <T> ListenableFuture<T>.await(): T = get(20, TimeUnit.SECONDS)

    private fun connect(): MediaBrowser {
        val service = SessionToken(context, ComponentName(context, DeutsiaMediaLibraryService::class.java))
        return main { MediaBrowser.Builder(context, service).buildAsync() }.await()
    }

    private fun children(node: String): List<MediaItem> = main { browser!!.getChildren(node, 0, 1000, null) }.await().value.orEmpty()

    private fun play(id: String) {
        main { browser!!.setMediaItem(MediaItem.Builder().setMediaId(id).build()) }
        Thread.sleep(1_000)
    }

    /** A browser shows its own guess until the player changes, so a new one tells what the player really has. */
    private fun hasItems(): Boolean = connect().let { other -> main { (other.mediaItemCount > 0).also { other.release() } } }

    @Test
    fun theCarSeesNoStationWhileTheLibraryIsLocked() {
        browser = connect()
        val file = own.file.readBytes()
        StretchCount.argon2.set(0)

        val folders = children(main { browser!!.getLibraryRoot(null) }.await().value!!.mediaId).map { it.mediaId }
        assertEquals(2, folders.size)
        assertEquals(listOf(0, 0), folders.map { children(it).size })
        // The car may still have an item from before
        play("station:1")
        assertFalse(hasItems())
        assertTrue(RadioDatabase.isLocked(context))
        assertArrayEquals(file, own.file.readBytes())
        assertEquals(0, StretchCount.argon2.get())

        own.logIn(PASSWORD)
        val stations = children(folders.last())
        assertEquals(ALL, stations.map { it.mediaMetadata.title.toString() }.sorted())

        // The same request, so that the empty player above means something
        play("station:${RadioDatabase.getDatabase(context).run { runBlocking { radioDao().getAllStationsSync() } }.first().id}")
        assertTrue(hasItems())

        // Left again: what is asked now is refused as before
        LibraryLock.lock(context)
        assertEquals(0, children(folders.last()).size)
        assertTrue(main { browser!!.isConnected })
        assertEquals(ALL, runBlocking { own.logIn(PASSWORD); own.names() })
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        val ALL = listOf("Eins", "Zwei")
    }
}
