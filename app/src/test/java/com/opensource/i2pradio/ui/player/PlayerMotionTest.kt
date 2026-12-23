package com.opensource.i2pradio.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The player grows out of the mini player or comes up from below, and never changes from one to the other on the way. */
class PlayerMotionTest {
    private val motion = PlayerMotion().apply { player[PlayerPart.BODY] = Rect(0f, 100f, 400f, 800f) }
    private val mini = Rect(10f, 700f, 390f, 780f)

    private fun at(open: Float) = runBlocking { motion.open.snapTo(open) }
    private fun comes() {
        motion.there += PlayerPart.BODY
        motion.mini[PlayerPart.BODY] = mini
    }
    private fun goes() {
        motion.there -= PlayerPart.BODY
    }

    private fun grows() {
        assertEquals(0f, motion.below(1000f))
        at(0f)
        assertEquals(mini.topLeft - Offset(0f, 100f), motion.rect(PlayerPart.BODY)?.topLeft)
    }

    private fun slides(far: Float) {
        assertEquals(far, motion.below(1000f), 0.01f)
        assertEquals(Offset.Zero, motion.rect(PlayerPart.BODY)?.topLeft)
    }

    @Test
    fun aMiniPlayerThatComesLaterChangesNothing() {
        // The keyboard was open, and the dock empty.
        motion.begin(miniShown = true)
        slides(1000f)
        comes()
        at(0.4f)
        slides(600f)
        // Nor does going back at once.
        motion.begin(miniShown = true)
        slides(600f)
        at(1f)
        motion.begin(miniShown = true)
        at(0.5f)
        grows()
    }

    @Test
    fun aMiniPlayerThatLeavesIsStillWhereThePlayerGoes() {
        comes()
        at(1f)
        motion.begin(miniShown = true)
        goes()
        at(0.5f)
        grows()
        // But the next time there is none.
        motion.begin(miniShown = true)
        slides(1000f)
    }

    @Test
    fun aHiddenMiniPlayerIsNoPlaceToGoTo() {
        comes()
        at(1f)
        motion.begin(miniShown = false)
        at(0.25f)
        slides(750f)
    }
}
