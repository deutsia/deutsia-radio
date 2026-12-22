package com.opensource.i2pradio.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString

/** Rename genres, or take them away. "Other" is where their stations go, so it is not in the list. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GenresPage(model: LibraryModel, page: LibraryPage) {
    val genres = genresOf(page.genres).filter { !it.isOther }
    val ticked = model.genresTicked
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val chosen = genres.filter { it.name in ticked.orEmpty() }
    val select = radioString(R.string.lib_select)
    val large = LocalDensity.current.fontScale > 1.3f
    fun tick(genre: Genre) {
        val now = ticked.orEmpty()
        model.genresTicked = (if (genre.name in now) now - genre.name else now + genre.name).ifEmpty { null }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (ticked != null) SelectingHeader(chosen.size, { model.goBack() }) { model.genresTicked = genres.mapTo(mutableSetOf()) { it.name } }
            else Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 8.dp, end = 8.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconAction(RadioIcons.back, radioString(R.string.lib_back), { model.goBack() })
                RadioText(
                    radioString(R.string.manage_genres), Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() }, RadioType.heading
                )
                if (genres.isNotEmpty()) TextAction(select, { model.genresTicked = emptySet() })
            }
            if (genres.isEmpty()) return@Column RadioText(
                radioString(R.string.manage_genres_empty), Modifier.padding(20.dp), color = RadioTheme.colors.ink2
            )
            RadioText(radioString(R.string.lib_genres_note), Modifier.padding(horizontal = 20.dp, vertical = 6.dp), RadioType.meta, RadioTheme.colors.ink2)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = if (chosen.isEmpty()) 20.dp else 92.dp)) {
                items(genres, { it.name }) { genre ->
                    val on = genre.name in ticked.orEmpty()
                    val count = counted(R.plurals.lib_stations, genre.stations)
                    Row(
                        Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RadioShapes.playingRow)
                            .background(if (on) RadioTheme.colors.panel else Color.Transparent)
                            .combinedClickable(onLongClickLabel = select, onLongClick = { tick(genre) }) { if (ticked != null) tick(genre) else renaming = genre.name }
                            .semantics { if (ticked != null) selected = on }
                            .heightIn(min = 60.dp).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (on) Glyph(RadioIcons.check, 22.dp)
                        Column(Modifier.weight(1f).padding(start = if (on) 12.dp else 0.dp, top = 6.dp, bottom = 6.dp)) {
                            RadioText(foreign(genre.name), style = RadioType.rowName)
                            if (large) RadioText(count, style = RadioType.meta, color = RadioTheme.colors.ink2)
                        }
                        if (!large) RadioText(count, Modifier.padding(horizontal = 8.dp), RadioType.meta, RadioTheme.colors.ink2)
                        if (ticked == null) {
                            IconAction(RadioIcons.pencil, radioString(R.string.lib_rename_said, foreign(genre.name)), { renaming = genre.name }, size = 21.dp)
                            IconAction(RadioIcons.trash, radioString(R.string.lib_delete_said, foreign(genre.name)), { deleting = listOf(genre.name) }, size = 21.dp)
                        }
                    }
                }
            }
        }
        if (chosen.isNotEmpty()) Box(Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
            RedButton(radioString(R.string.lib_delete_count, chosen.size.toString()), RadioIcons.trash) { deleting = chosen.map { it.name } }
        }
    }
    val resources = LocalContext.current.resources
    genres.firstOrNull { it.name == renaming }?.let { genre ->
        RenameSheet(genre, { renaming = null }) { name ->
            renaming = null
            model.renameGenres(genre.written, resources.genreToWrite(name))
        }
    }
    val leaving = genres.filter { it.name in deleting }
    if (leaving.isNotEmpty()) RadioSheet(
        if (leaving.size == 1) radioString(R.string.lib_delete_genre, foreign(leaving[0].name)) else radioString(R.string.genres_delete_selected_title),
        { deleting = emptyList() }
    ) {
        RadioText(
            counted(R.plurals.lib_stations, leaving.sumOf { it.stations }) + "\n" + radioString(R.string.lib_genres_note),
            Modifier.padding(bottom = 16.dp)
        )
        RedButton(radioString(R.string.button_delete), RadioIcons.trash) {
            model.renameGenres(leaving.flatMapTo(mutableSetOf()) { it.written }, OTHER)
            model.genresTicked = null
            deleting = emptyList()
        }
        SecondaryButton(radioString(R.string.button_cancel), { deleting = emptyList() }, Modifier.fillMaxWidth().padding(top = 10.dp))
    }
}

@Composable
private fun RenameSheet(genre: Genre, onClose: () -> Unit, onRename: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(genre.name) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val save = {
        val new = name.trim()
        if (new.isNotEmpty() && new != genre.name) onRename(new) else onClose()
    }
    RadioSheet(radioString(R.string.genre_rename_title), onClose) {
        RadioField(
            radioString(R.string.hint_genre), name, { name = it }, Modifier.padding(bottom = 14.dp), field = Modifier.focusRequester(focus),
            keyboard = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { save() })
        )
        PrimaryButton(radioString(R.string.button_save), save, Modifier.fillMaxWidth())
    }
}
