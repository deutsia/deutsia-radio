package com.opensource.i2pradio.ui.settings

import android.Manifest
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.opensource.i2pradio.R
import com.opensource.i2pradio.playback.RecordingPlayer
import com.opensource.i2pradio.recording.KeptRecording
import com.opensource.i2pradio.recording.RecordingMove
import com.opensource.i2pradio.recording.RecordingStorage
import com.opensource.i2pradio.recording.SealedRecordings
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.library.RedButton
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.schedule.dateAndTime
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.ui.state.lengthText
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.SealedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** What can be done with a recording that only the app can open. @param plays at once */
@Composable
internal fun SealedSheet(recording: KeptRecording, plays: Boolean, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var wanted by remember { mutableStateOf(plays) }
    var asksToSave by remember { mutableStateOf(false) }
    RadioSheet(foreign(recording.title), onDismiss, detail = dateAndTime(recording.startMillis)) {
        // It stops when the app is left: nobody could stop it from outside
        LifecycleResumeEffect(Unit) { onPauseOrDispose { wanted = false } }
        if (wanted) Sound(recording) else PrimaryButton(
            radioString(R.string.rec_play), { wanted = true }, Modifier.fillMaxWidth().padding(bottom = 10.dp), RadioIcons.play
        )
        if (asksToSave) {
            val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (!granted) Toast.makeText(context, R.string.recording_storage_permission_denied, Toast.LENGTH_LONG).show()
            }
            Note(radioString(R.string.rec_save_file_warning), Modifier.padding(bottom = 10.dp), warning = true)
            SecondaryButton(radioString(R.string.rec_save_file), {
                if (RecordingStorage.lacksSharedFolder(context)) access.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else {
                    save(context.applicationContext, recording)
                    onDismiss()
                }
            }, Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("save now"), RadioIcons.export)
        } else SecondaryButton(
            radioString(R.string.rec_save_file), { asksToSave = true }, Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("save"), RadioIcons.export
        )
        RadioText(radioString(R.string.rec_delete_detail), Modifier.padding(top = 6.dp, bottom = 10.dp), color = RadioTheme.colors.ink2)
        RedButton(radioString(R.string.rec_delete), RadioIcons.trash, onDelete)
    }
}

/** Goes on when the library is locked meanwhile. */
private fun save(app: Context, recording: KeptRecording) {
    appScope.launch(Dispatchers.IO) {
        val folder = try {
            RecordingMove.saveAsFile(app, recording, SealedRecordings.open(app, recording.sealed!!.file))
        } catch (_: IOException) {
            null
        }
        val texts = LocaleHelper.applyLanguage(app)
        if (folder != null) showToast(app, texts.getString(R.string.rec_saved_file, folder))
        else showToast(app, texts.getString(R.string.rec_not_saved_file), Toast.LENGTH_LONG, isFailure = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sound(recording: KeptRecording) {
    val context = LocalContext.current
    val c = RadioTheme.colors
    var player by remember { mutableStateOf<RecordingPlayer?>(null) }
    var hasFailed by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { player?.close(); player = null } }
    LaunchedEffect(recording.uri) {
        var reader: SealedFile.Reader? = null
        // The player belongs to this thread
        withContext(Dispatchers.Main) {
            try {
                withContext(Dispatchers.IO) { reader = SealedRecordings.open(context, recording.sealed!!.file) }
                player = RecordingPlayer(context, reader!!, recording.sealed!!.millis)
                reader = null
            } catch (_: IOException) {
                hasFailed = true
            } finally {
                // The sheet was closed meanwhile
                reader?.close()
            }
            while (true) {
                player?.look()
                delay(250)
            }
        }
    }
    val playing = player
    if (hasFailed || playing?.hasFailed == true) return Note(radioString(R.string.rec_no_play), Modifier.padding(bottom = 10.dp), warning = true)
    // The library would be locked with the screen, and the sound would end
    val view = LocalView.current
    val isPlaying = playing?.isPlaying == true
    DisposableEffect(isPlaying) {
        view.keepScreenOn = isPlaying
        onDispose { view.keepScreenOn = false }
    }
    var dragged by remember { mutableStateOf<Float?>(null) }
    val length = playing?.length ?: recording.sealed!!.millis
    val at = dragged?.toLong() ?: playing?.position ?: 0L
    val said = radioString(R.string.rec_position)
    val told = lengthText(at)
    if (playing?.canJump == true) Slider(
        at.toFloat().coerceIn(0f, length.toFloat()), { dragged = it },
        Modifier.semantics { contentDescription = said; stateDescription = told },
        valueRange = 0f..length.toFloat(),
        onValueChangeFinished = {
            dragged?.let { playing.jump(it.toLong()) }
            dragged = null
        },
        colors = SliderDefaults.colors(thumbColor = c.ink, activeTrackColor = c.ink, inactiveTrackColor = c.panel)
    )
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        RadioText(told, Modifier.testTag("position"), RadioType.meta.numbers, c.ink2)
        if (length > 0) RadioText(lengthText(length), style = RadioType.meta.numbers, color = c.ink2)
    }
    PrimaryButton(
        radioString(if (isPlaying) R.string.rec_pause else R.string.rec_play), { playing?.toggle() }, Modifier.fillMaxWidth().padding(bottom = 10.dp),
        if (isPlaying) null else RadioIcons.play, enabled = playing != null
    )
}
