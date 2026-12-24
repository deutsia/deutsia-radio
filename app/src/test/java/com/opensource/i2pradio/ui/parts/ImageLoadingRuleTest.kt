package com.opensource.i2pradio.ui.parts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A logo of a Tor or I2P station must never be fetched directly. StationArt chooses the loader
 * for the route, so in Compose no other file may load images.
 */
class ImageLoadingRuleTest {

    private val loaders = Regex("""\b(SubcomposeAsyncImage|AsyncImage|rememberAsyncImagePainter|AsyncImagePainter|LocalImageLoader)\b""")

    @Test
    fun onlyStationArtLoadsImagesInCompose() {
        val sources = File("src").listFiles { dir -> !dir.name.contains("test", ignoreCase = true) }!!
            .flatMap { it.walkTopDown().filter { file -> file.extension == "kt" || file.extension == "java" } }
        assertTrue("Run from the app folder", sources.size > 50)
        assertEquals(listOf("StationArt.kt"), sources.filter { loaders.containsMatchIn(it.readText()) }.map { it.name })
    }

    @Test
    fun noDefaultImageLoaderIsInstalled() {
        val build = File(".").listFiles { file -> file.name.startsWith("build.gradle") }!!.single().readText()
        assertTrue("coil-compose brings a loader that connects directly", !build.contains("coil-compose:"))
    }
}
