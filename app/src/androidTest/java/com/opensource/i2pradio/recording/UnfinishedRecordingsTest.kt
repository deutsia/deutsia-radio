package com.opensource.i2pradio.recording

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UnfinishedRecordingsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val added = mutableListOf<Uri>()

    private fun pendingFile(folder: String, bytes: Int): Uri {
        val collection =
            if (folder.startsWith("Music")) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "unfinished_test_${System.nanoTime()}.mp3")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })!!
        resolver.openOutputStream(uri)!!.use { it.write(ByteArray(bytes)) }
        added += uri
        return uri
    }

    /** Null if the file is gone. */
    @Suppress("DEPRECATION")
    private fun isPending(uri: Uri): Boolean? {
        val collection = Uri.parse(uri.toString().substringBeforeLast('/'))
        return resolver.query(
            MediaStore.setIncludePending(collection), arrayOf(MediaStore.MediaColumns.IS_PENDING),
            "${MediaStore.MediaColumns._ID} = ${ContentUris.parseId(uri)}", null, null
        )!!.use { if (it.moveToFirst()) it.getInt(0) == 1 else null }
    }

    @After
    fun tearDown() = added.filter { isPending(it) != null }.forEach { resolver.delete(it, null, null) }

    @Test
    fun leftoversInSharedFoldersAreFinishedOrDeleted() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val music = pendingFile(RecordingStorage.MUSIC_FOLDER, 5000)
        val download = pendingFile(RecordingStorage.DOWNLOAD_FOLDER, 5000)
        val empty = pendingFile(RecordingStorage.MUSIC_FOLDER, 10)
        val elsewhere = pendingFile("Music/something else", 5000)
        val running = UnfinishedRecordings.createMedia { pendingFile(RecordingStorage.MUSIC_FOLDER, 5000) }!!

        UnfinishedRecordings.finishAll(context)

        assertEquals("music", false, isPending(music))
        assertEquals("download", false, isPending(download))
        assertNull("next to nothing in it", isPending(empty))
        assertEquals("not a recording", true, isPending(elsewhere))
        assertEquals("still being recorded", true, isPending(running))
    }

    /** Before Android 10. The test needs the permission for the storage. */
    @Test
    fun aFileInTheMusicFolderIsListedAndToldToMusicAppsWhenItIsFinished() {
        assumeTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val name = "Unfinished_${System.nanoTime()}_20261224_103311"
        val recording = RecordingStorage(context).create(name, "mp3", segmented = false)
        recording.stream.use { it.write(ByteArray(5000)) }
        fun listed() = SavedRecordings.list(context).find { it.fileName == "$name.mp3" }
        @Suppress("DEPRECATION")
        fun isKnown() = resolver.query(
            MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DATA} LIKE ?", arrayOf("%$name.mp3"), null
        )!!.use { it.count > 0 }
        fun waitFor(what: () -> Boolean) {
            val end = System.nanoTime() + 10_000_000_000
            while (!what()) {
                assertTrue("Waited too long", System.nanoTime() < end)
                Thread.sleep(50)
            }
        }
        assertNull("still being recorded", listed())
        recording.keep()
        waitFor { isKnown() }
        assertTrue(SavedRecordings.delete(context, listed()!!))
        waitFor { !isKnown() }
    }

    @Test
    fun notedFilesAreKeptUnlessEmptyAndThenForgotten() {
        val folder = File(context.cacheDir, "unfinished_test").apply { mkdirs() }
        try {
            val good = File(folder, "good.mp3").apply { writeBytes(ByteArray(5000)) }
            val empty = File(folder, "empty.mp3").apply { writeBytes(ByteArray(10)) }
            val running = File(folder, "running.mp3").apply { createNewFile() }
            val prefs = context.getSharedPreferences("unfinished_recordings", 0)
            prefs.edit().putStringSet("files", setOf(good, empty).map { Uri.fromFile(it).toString() }.toSet()).commit()
            UnfinishedRecordings.opened(context, Uri.fromFile(running))

            UnfinishedRecordings.finishAll(context)

            assertTrue(good.exists())
            assertFalse(empty.exists())
            assertTrue(running.exists())
            assertEquals(setOf(Uri.fromFile(running).toString()), prefs.getStringSet("files", null))
            UnfinishedRecordings.closed(context, Uri.fromFile(running))
            assertEquals(emptySet<String>(), prefs.getStringSet("files", null))
        } finally {
            folder.deleteRecursively()
        }
    }
}
