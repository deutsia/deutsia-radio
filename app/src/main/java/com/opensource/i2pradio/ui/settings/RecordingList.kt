package com.opensource.i2pradio.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.KeptRecording
import com.opensource.i2pradio.recording.SavedRecordings
import com.opensource.i2pradio.ui.library.RedButton
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.schedule.dateAndTime
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** So many are shown until the user asks for all. */
private const val FEW = 4

/** A touch opens a recording in the music app of the phone. [folder] only says that another one was chosen, [scheduled] that one began or ended. */
@Composable
internal fun RecordingList(folder: String?, scheduled: Any?) {
    val context = LocalContext.current
    val ended by remember { RadioStates.get(context).playback.map { it.lastRecording?.id }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<KeptRecording>?>(null) }
    var looks by remember { mutableIntStateOf(0) }
    var all by rememberSaveable { mutableStateOf(false) }
    var asked by remember { mutableStateOf<KeptRecording?>(null) }
    // Another app may have deleted one meanwhile.
    LifecycleResumeEffect(Unit) {
        looks++
        onPauseOrDispose { }
    }
    LaunchedEffect(looks, folder, scheduled, ended) { list = withContext(Dispatchers.IO) { SavedRecordings.list(context) } }

    SectionTitle(radioString(R.string.rec_title), Modifier.padding(start = 6.dp, top = 6.dp, bottom = 4.dp))
    val found = list ?: return
    if (found.isEmpty()) return RadioText(radioString(R.string.rec_none), Modifier.padding(horizontal = 6.dp, vertical = 6.dp), color = RadioTheme.colors.ink2)
    Column(Modifier.testTag("recordings")) {
        for (recording in if (all) found else found.take(FEW)) {
            val name = foreign(recording.title)
            ListLine(
                name, detail = dateAndTime(recording.startMillis) + radioString(R.string.list_separator) + foreign(Formatter.formatShortFileSize(context, recording.bytes)),
                icon = RadioIcons.play, onClick = { open(context, recording) },
                trailing = { IconAction(RadioIcons.more, radioString(R.string.rec_more, name), { asked = recording }) }
            )
        }
    }
    if (!all && found.size > FEW) ActionChip(radioString(R.string.rec_all, found.size.toString()), { all = true }, Modifier.padding(start = 6.dp, top = 4.dp))

    asked?.let { recording ->
        val close = { asked = null }
        RadioSheet(foreign(recording.title), close, detail = dateAndTime(recording.startMillis)) {
            SecondaryButton(radioString(R.string.rec_share), { close(); share(context, recording) }, Modifier.fillMaxWidth().padding(bottom = 10.dp), RadioIcons.export)
            RadioText(radioString(R.string.rec_delete_detail), Modifier.padding(top = 6.dp, bottom = 10.dp), color = RadioTheme.colors.ink2)
            RedButton(radioString(R.string.rec_delete), RadioIcons.trash) {
                close()
                scope.launch {
                    val gone = withContext(Dispatchers.IO) { SavedRecordings.delete(context, recording) }
                    if (!gone) tell(context, R.string.rec_not_deleted)
                    looks++
                }
            }
        }
    }
}

private fun open(context: Context, recording: KeptRecording) = start(
    context, Intent(Intent.ACTION_VIEW).setDataAndType(recording.uri, recording.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
)

private fun share(context: Context, recording: KeptRecording) {
    val send = Intent(Intent.ACTION_SEND).setType(recording.mimeType).putExtra(Intent.EXTRA_STREAM, recording.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The list of apps only passes the right on for what is in the clip.
    send.clipData = ClipData.newRawUri(null, recording.uri)
    start(context, Intent.createChooser(send, null))
}

private fun start(context: Context, intent: Intent) = try {
    context.startActivity(intent)
} catch (_: ActivityNotFoundException) {
    tell(context, R.string.rec_no_app)
} catch (_: SecurityException) {
    // The folder was taken back meanwhile.
    tell(context, R.string.rec_no_app)
}

private fun tell(context: Context, text: Int) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
