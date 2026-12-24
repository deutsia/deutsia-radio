package com.opensource.i2pradio.ui.parts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import coil.size.Size
import coil.transform.Transformation
import com.opensource.i2pradio.ui.theme.StationColor
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min

/**
 * Fits a whole logo onto a square of its own edge colour, with a little space round it. A logo
 * is never cropped and never enlarged: one that is too small fails here, and the plate stays.
 */
internal class LogoOnTile(private val side: Int, private val onColor: (StationColor) -> Unit) : Transformation {

    override val cacheKey = "logo-on-tile-$side"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        if (min(input.width, input.height) < LEAST) throw IOException("The logo is too small")
        val sample = sample(input)
        onColor(stationColorOf(sample))
        val tile = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        canvas.drawColor(edgeColor(sample, GRID))
        val scale = min(1f, side * (1 - 2 * PADDING) / maxOf(input.width, input.height))
        val width = input.width * scale
        val height = input.height * scale
        val left = (side - width) / 2
        val top = (side - height) / 2
        canvas.drawBitmap(input, null, RectF(left, top, left + width, top + height), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return tile
    }

    private fun sample(input: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(input, GRID, GRID, true)
        val pixels = IntArray(GRID * GRID)
        small.getPixels(pixels, 0, GRID, 0, 0, GRID, GRID)
        if (small !== input) small.recycle()
        return pixels
    }

    companion object {
        /** The short side of the smallest logo that is shown, in pixels. */
        const val LEAST = 96
        private const val PADDING = 0.08f
        private const val GRID = 24

        /** The colour round the edge of a [side] by [side] picture. Behind a clear edge: what the logo stands out from. */
        internal fun edgeColor(pixels: IntArray, side: Int): Int {
            val edge = pixels.indices.filter { i ->
                val x = i % side
                val y = i / side
                x == 0 || y == 0 || x == side - 1 || y == side - 1
            }.map { pixels[it] }
            val solid = edge.filter { alpha(it) > 200 }
            if (solid.size * 2 >= edge.size) return middle(solid)
            val drawn = pixels.filter { alpha(it) > 128 }
            val light = drawn.isNotEmpty() && luminance(average(drawn)) > 0.6
            return if (light) 0xFF1D1D1D.toInt() else Color.WHITE
        }

        /** The station colour nearest to the hue that covers most of the logo. A grey logo gets Slate. */
        internal fun stationColorOf(pixels: IntArray): StationColor {
            val weights = FloatArray(HUES)
            var all = 0
            for (pixel in pixels) {
                if (alpha(pixel) < 128) continue
                all++
                val (hue, saturation, lightness) = hsl(pixel)
                val strength = saturation * (1 - abs(2 * lightness - 1))
                if (strength > 0.12f) weights[(hue / 360 * HUES).toInt() % HUES] += strength
            }
            if (all == 0 || weights.sum() < all * 0.02f) return StationColor.SLATE
            // With its neighbours, or a hue on the border between two would lose to a weaker one.
            val best = weights.indices.maxBy { weights[it] + (weights[(it + 1) % HUES] + weights[(it + HUES - 1) % HUES]) / 2 }
            val hue = (best + 0.5f) * 360 / HUES
            return StationColor.entries.filter { it != StationColor.SLATE }.minBy { away(hue, hues.getValue(it)) }
        }

        private const val HUES = 24

        private val hues by lazy {
            StationColor.entries.associateWith { c ->
                hsl(argb(c.bright.red, c.bright.green, c.bright.blue))[0]
            }
        }

        private fun away(a: Float, b: Float) = abs(a - b).let { min(it, 360 - it) }

        // Plain arithmetic instead of android.graphics.Color, which does nothing in unit tests.
        private fun argb(r: Float, g: Float, b: Float) =
            (0xFF shl 24) or ((r * 255).toInt() shl 16) or ((g * 255).toInt() shl 8) or (b * 255).toInt()

        private fun alpha(pixel: Int) = pixel ushr 24
        private fun hsl(pixel: Int) = FloatArray(3).also {
            ColorUtils.RGBToHSL((pixel shr 16) and 0xFF, (pixel shr 8) and 0xFF, pixel and 0xFF, it)
        }

        private fun luminance(pixel: Int) =
            (0.2126 * ((pixel shr 16) and 0xFF) + 0.7152 * ((pixel shr 8) and 0xFF) + 0.0722 * (pixel and 0xFF)) / 255

        /** Not the average, which letters that touch the edge would tint. */
        private fun middle(pixels: List<Int>): Int {
            fun median(shift: Int) = pixels.map { (it shr shift) and 0xFF }.sorted()[pixels.size / 2]
            return (0xFF shl 24) or (median(16) shl 16) or (median(8) shl 8) or median(0)
        }

        private fun average(pixels: List<Int>): Int {
            fun mean(shift: Int) = pixels.sumOf { (it shr shift) and 0xFF } / pixels.size
            return (0xFF shl 24) or (mean(16) shl 16) or (mean(8) shl 8) or mean(0)
        }
    }
}
