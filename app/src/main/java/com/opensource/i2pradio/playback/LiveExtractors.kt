package com.opensource.i2pradio.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.wav.WavExtractor

/**
 * A WAV file begins with its length, so a live station makes one up, usually hours. When such a
 * stream dropped, the player believed it and went on without a sound until that time was over.
 * Without a length it ends with the sound, as every other stream does, and is connected again.
 *
 * @param address of the station, if the player does not get it
 */
@OptIn(UnstableApi::class)
internal class LiveExtractors(private val address: Uri? = null) : ExtractorsFactory {
    private val usual = DefaultExtractorsFactory()

    override fun createExtractors(): Array<Extractor> = createExtractors(Uri.EMPTY, emptyMap())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        usual.createExtractors(address ?: uri, responseHeaders).map { if (it is WavExtractor) WithoutLength(it) else it }.toTypedArray()

    private class WithoutLength(private val wav: Extractor) : Extractor by wav {
        override fun init(output: ExtractorOutput) = wav.init(object : ExtractorOutput by output {
            override fun seekMap(seekMap: SeekMap) = output.seekMap(SeekMap.Unseekable(C.TIME_UNSET))
        })
    }
}
