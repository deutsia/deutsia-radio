package com.opensource.i2pradio.playback

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.ui.parts.LogoOnTile
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.platePicture
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioColors
import com.opensource.i2pradio.util.SecureImageLoader
import kotlinx.coroutines.CancellationException

/** The pictures of the stations outside the app: for the notification, the media controls and the car. */
object StationPictures {
    /** Sharp enough for a car, and small enough to be handed to other apps. */
    const val SIDE = 320

    private fun colors(context: Context): RadioColors {
        val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return Look.stored(context).colors(context, dark)
    }

    /** Equal for plates that look the same. */
    fun plateKey(context: Context, station: RadioStation): Any {
        val look = PlateLook.of(station)
        return look to colors(context).plate(look.color)
    }

    fun plate(context: Context, station: RadioStation): Bitmap =
        platePicture(context, PlateLook.of(station), colors(context), SIDE)

    /** The logo on a square tile, or null. Loaded over the same routes as in the app. */
    suspend fun logo(context: Context, uri: String, owner: LogoOwner): Bitmap? = try {
        val request = ImageRequest.Builder(context)
            .data(uri)
            .size(SIDE).scale(Scale.FILL).precision(Precision.INEXACT)
            .transformations(LogoOnTile(SIDE) {})
            .allowHardware(false)
            .build()
        val result = SecureImageLoader.execute(context, request, owner)
        ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.e("StationPictures", "Failed to load a logo: ${e.javaClass.simpleName}")
        null
    }

    /** The radio of the app, where no name may be shown. */
    fun nameless(context: Context): Bitmap {
        val picture = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val colors = colors(context)
        picture.eraseColor(colors.off.toArgb())
        val radio = ContextCompat.getDrawable(context, R.drawable.ic_media_radio)!!
        val edge = SIDE / 4
        radio.setBounds(edge, edge, SIDE - edge, SIDE - edge)
        // Faint, because the media controls of the system write over it.
        radio.setTint(colors.offOn.copy(alpha = 0.3f).toArgb())
        radio.draw(Canvas(picture))
        return picture
    }
}
