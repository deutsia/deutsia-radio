package com.opensource.i2pradio.auto

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.media.MediaSessionManager
import androidx.media.MediaSessionManager.RemoteUserInfo
import java.security.MessageDigest

/** What a caller of [DeutsiaMediaLibraryService] may do. */
internal enum class CarGuest { NOBODY, CONTROLS, EVERYTHING }

/** The service has to be open for the car, so every app on the phone can knock. */
internal object CarGuests {

    const val ANDROID_AUTO = "com.google.android.projection.gearhead"

    /**
     * SHA-256 of the certificates that Google signs Android Auto with, the older and the newer one, as
     * Android's own example player lists them (github.com/android/uamp, allowed_media_browser_callers.xml).
     */
    private val ANDROID_AUTO_KEYS = setOf(
        "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf",
        "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295"
    )

    /** Android 7 and 8 do not say who uses the controls, but let only those have them that may. */
    private const val UNKNOWN_CALLER = "android.media.session.MediaController"

    fun of(context: Context, name: String, uid: Int): CarGuest {
        val packages = context.packageManager
        return when {
            uid == Process.myUid() -> CarGuest.EVERYTHING
            name == UNKNOWN_CALLER && uid < 0 -> if (Build.VERSION.SDK_INT < 28) CarGuest.CONTROLS else CarGuest.NOBODY
            uid < 0 -> CarGuest.NOBODY
            // Android itself, with Bluetooth.
            uid < Process.FIRST_APPLICATION_UID -> CarGuest.EVERYTHING
            // The name is only what the caller says.
            packages.getPackagesForUid(uid)?.contains(name) != true -> CarGuest.NOBODY
            // Only parts of the system can have it, such as the media panel or the player of a car that runs Android.
            packages.checkPermission(android.Manifest.permission.MEDIA_CONTENT_CONTROL, name) == PackageManager.PERMISSION_GRANTED -> CarGuest.EVERYTHING
            name == ANDROID_AUTO && keysOf(packages, name).any { it in ANDROID_AUTO_KEYS } -> CarGuest.EVERYTHING
            // Those that the user lets read the notifications, such as the app of a watch.
            MediaSessionManager.getSessionManager(context).isTrustedForMediaControl(RemoteUserInfo(name, -1, uid)) -> CarGuest.CONTROLS
            else -> CarGuest.NOBODY
        }
    }

    /** With the keys that it had before. Android has checked that each hands over to the next. */
    @SuppressLint("PackageManagerGetSignatures") // All of them have to be known here, or it is not Android Auto.
    @Suppress("DEPRECATION")
    private fun keysOf(packages: PackageManager, name: String): List<String> = try {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            packages.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.takeUnless { it.hasMultipleSigners() }?.signingCertificateHistory
        } else {
            packages.getPackageInfo(name, PackageManager.GET_SIGNATURES).signatures?.takeIf { it.size == 1 }
        }
        signatures.orEmpty().map { key -> MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) } }
    } catch (e: PackageManager.NameNotFoundException) {
        emptyList()
    }
}
