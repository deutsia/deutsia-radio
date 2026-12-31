package com.opensource.i2pradio.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.connection.LOGIN_WAYS
import com.opensource.i2pradio.ui.connection.Socks4Note
import com.opensource.i2pradio.ui.connection.asksForLoginWay
import com.opensource.i2pradio.ui.connection.inEffect
import com.opensource.i2pradio.ui.connection.label
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.OwnPictures

/** Add a station, or change one. [genres] are those of the library, [torOfApp] is Tor by InviZible. */
@Composable
fun EditorPage(
    model: EditorModel, genres: Map<String, Int>, torOfApp: Boolean, onClose: () -> Unit, onSave: () -> Unit, onPickImage: () -> Unit,
    /** The user does not want to keep what was typed. */
    onDiscarded: () -> Unit
) {
    val form = model.form ?: return
    val focus = remember { FormField.entries.associateWith { FocusRequester() } }
    LaunchedEffect(model.tries) {
        // The error of a picture has no field that could take the focus.
        if (model.tries > 0) model.errors.keys.filter { it != FormField.COVER }.minOrNull()?.let { runCatching { focus.getValue(it).requestFocus() } }
    }
    Column(Modifier.fillMaxSize().background(RadioTheme.colors.page), horizontalAlignment = Alignment.CenterHorizontally) {
        val head = @Composable {
            Row(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 60.dp).padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                Arrangement.spacedBy(4.dp), Alignment.CenterVertically
            ) {
                IconAction(RadioIcons.close, radioString(R.string.button_close), onClose)
                RadioText(
                    radioString(if (form.isNew) R.string.edit_add_title else R.string.edit_title),
                    Modifier.weight(1f).semantics { heading() }, RadioType.heading
                )
                PrimaryButton(radioString(R.string.button_save), onSave, Modifier.testTag("save"))
            }
        }
        // Above the keyboard of a phone on its side is only room for the field.
        val low = ShellFrame.current.low
        if (!low) head()
        Column(
            Modifier.weight(1f).widthIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 28.dp),
            Arrangement.spacedBy(10.dp)
        ) {
            if (low) head()
            Cover(model, form, onPickImage)
            val error = @Composable { field: FormField -> model.errors[field]?.let { radioString(it) } }
            RadioField(
                radioString(R.string.edit_name), form.name, { model.change(form.copy(name = it)) }, Modifier.testTag("name"), error(FormField.NAME),
                KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Next), field = Modifier.focusRequester(focus.getValue(FormField.NAME))
            )
            RadioField(
                radioString(R.string.edit_address), form.address, { model.change(form.withAddress(it)) }, Modifier.testTag("address"), error(FormField.ADDRESS),
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                field = Modifier.focusRequester(focus.getValue(FormField.ADDRESS)), leftToRight = true
            )
            GenreField(form.genre, genres) { model.change(form.copy(genre = it)) }
            SectionTitle(radioString(R.string.edit_reach), Modifier.padding(start = 2.dp, top = 8.dp))
            Reach(model, form)
            Proxy(model, form, torOfApp, error, focus)
        }
    }
    if (model.asksToDiscard) RadioSheet(radioString(R.string.edit_discard_title), model::keepEditing) {
        PrimaryButton(radioString(R.string.edit_keep), model::keepEditing, Modifier.fillMaxWidth().padding(bottom = 10.dp))
        RedButton(radioString(R.string.edit_discard), null) {
            model.close()
            onDiscarded()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Cover(model: EditorModel, form: StationForm, onPickImage: () -> Unit) {
    // A picture of the phone has an address too, but nobody wants to see it.
    val own = OwnPictures.isOwn(form.cover)
    var typing by rememberSaveable(form.id) { mutableStateOf(form.cover.isNotEmpty() && !own) }
    // The picture is asked for when its address is complete, not for every letter.
    var inField by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(form.cover) }
    if (!inField) asked = form.cover
    val keyboard = LocalFocusManager.current
    val c = RadioTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        val plate = remember(form.name, form.id, form.address) {
            PlateLook.of(if (form.isNew) form.address else form.id.toString(), form.name.ifBlank { "?" })
        }
        StationArt(asked.trim().ifEmpty { null }, form.logoOwner, plate, 92.dp)
        Column(Modifier.weight(1f)) {
            RadioText(radioString(R.string.edit_cover), style = RadioType.label)
            RadioText(
                radioString(if (own) R.string.edit_cover_own else if (form.cover.isNotEmpty()) R.string.edit_cover_url_used else R.string.edit_cover_drawn),
                Modifier.padding(top = 2.dp), RadioType.meta, c.ink2
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(radioString(R.string.edit_image), own, { typing = false; onPickImage() }, leading = { Glyph(RadioIcons.image, 16.dp) })
                ChoiceChip(radioString(R.string.edit_url), typing, { typing = true }, leading = { Glyph(RadioIcons.link, 16.dp) })
                if (form.cover.isNotEmpty()) ActionChip(radioString(R.string.button_clear), {
                    typing = false
                    model.change(form.copy(cover = ""))
                })
            }
        }
    }
    model.errors[FormField.COVER]?.let {
        RadioText(radioString(it), Modifier.padding(start = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, RadioType.meta, c.badText)
    }
    if (typing) RadioField(
        radioString(R.string.edit_cover_address), if (own) "" else form.cover, { model.change(form.copy(cover = it)) }, Modifier.testTag("cover"),
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        actions = KeyboardActions(onDone = { keyboard.clearFocus() }),
        field = Modifier.onFocusChanged { inField = it.isFocused }, leftToRight = true
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenreField(genre: String, counts: Map<String, Int>, onChange: (String) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    RadioField(
        radioString(R.string.hint_genre), genre, onChange, Modifier.testTag("genre"),
        keyboard = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        trailing = { IconAction(RadioIcons.down, radioString(R.string.edit_pick_genre), { picking = true }, size = 18.dp) }
    )
    if (picking) RadioSheet(radioString(R.string.edit_pick_genre), { picking = false }) {
        FlowRow(Modifier.fillMaxWidth().padding(bottom = 12.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            genresToPick(counts).forEach { name ->
                ChoiceChip(foreign(name), name.equals(genre.trim(), ignoreCase = true), { onChange(name); picking = false })
            }
        }
    }
}

@Composable
private fun Reach(model: EditorModel, form: StationForm) = Column(Modifier.selectableGroup()) {
    val choices = listOf(
        Triple(null, RouteSign.OWN, R.string.edit_by_address), Triple(ProxyType.TOR, RouteSign.TOR, R.string.way_tor),
        Triple(ProxyType.I2P, RouteSign.I2P, R.string.way_i2p), Triple(ProxyType.CUSTOM, RouteSign.PROXY, R.string.edit_own_proxy)
    )
    choices.forEach { (type, sign, text) ->
        ListChoice(
            radioString(text), form.way == (type ?: ProxyType.NONE), { model.change(form.choose(type)) },
            leading = { RouteSignIcon(sign, 21.dp, LocalContentColor.current) }
        )
    }
}

private fun ProxyType.word() = when (this) {
    ProxyType.TOR -> "Tor"
    ProxyType.I2P -> "I2P"
    ProxyType.CUSTOM, ProxyType.NONE -> ""
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Proxy(
    model: EditorModel, form: StationForm, torOfApp: Boolean, error: @Composable (FormField) -> String?, focus: Map<FormField, FocusRequester>
) {
    val c = RadioTheme.colors
    val ending = if (form.ofAddress == ProxyType.TOR) ".onion" else ".i2p"
    if (form.cannotOpen) Note(radioString(R.string.edit_cannot_open, foreign(ending), form.way.word()), warning = true)
    val custom = form.way == ProxyType.CUSTOM
    if (custom) Choices(R.string.hint_protocol, ProxyProtocol.entries, form.protocol, { it.name }) { model.change(form.copy(protocol = it)) }
    if (form.asksForProxy(torOfApp)) {
        val hostLabel = if (custom) radioString(R.string.hint_proxy_host) else radioString(R.string.edit_host, form.way.word())
        val host = @Composable { modifier: Modifier ->
            RadioField(
                hostLabel, form.host, { model.change(form.copy(host = it)) }, modifier.testTag("host"), error(FormField.HOST),
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                field = Modifier.focusRequester(focus.getValue(FormField.HOST)), leftToRight = true
            )
        }
        val port = @Composable { modifier: Modifier ->
            RadioField(
                radioString(R.string.edit_port), form.port, { model.change(form.copy(port = it)) }, modifier.testTag("port"), error(FormField.PORT),
                KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = if (custom) ImeAction.Next else ImeAction.Done),
                field = Modifier.focusRequester(focus.getValue(FormField.PORT)), leftToRight = true
            )
        }
        if (LocalDensity.current.fontScale >= 1.4f) {
            host(Modifier)
            port(Modifier)
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            host(Modifier.weight(2.3f))
            port(Modifier.weight(1f))
        }
    }
    if (custom) {
        RadioField(
            radioString(R.string.hint_username_optional), form.user, { model.change(form.copy(user = it)) },
            keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), leftToRight = true
        )
        var seen by remember { mutableStateOf(false) }
        RadioField(
            radioString(R.string.hint_password_optional), form.password.orEmpty(), { model.change(form.copy(password = it)) }, Modifier.testTag("password"),
            if (model.isPasswordLost) radioString(R.string.auth_enter_password) else null,
            keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            visual = if (seen) VisualTransformation.None else PasswordVisualTransformation(),
            field = Modifier.focusRequester(focus.getValue(FormField.PASSWORD)), leftToRight = true
        )
        if (!form.password.isNullOrEmpty()) ActionChip(radioString(if (seen) R.string.edit_hide_password else R.string.edit_show_password), { seen = !seen })
        if (asksForLoginWay(form.protocol, form.user, form.password.orEmpty()))
            Choices(R.string.hint_auth_method, LOGIN_WAYS, form.auth.inEffect, { radioString(it.label) }) { model.change(form.copy(auth = it)) }
        RadioField(
            radioString(R.string.hint_connection_timeout), form.timeout, { model.change(form.copy(timeout = it)) }, Modifier.testTag("timeout"), error(FormField.TIMEOUT),
            KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            field = Modifier.focusRequester(focus.getValue(FormField.TIMEOUT))
        )
        if (form.protocol == ProxyProtocol.SOCKS4) Socks4Note()
        if (form.protocol == ProxyProtocol.HTTPS) RadioText(radioString(R.string.conn_https), Modifier.padding(horizontal = 2.dp), RadioType.meta, c.ink2)
    }
    val words = listOfNotNull(
        if (form.chosen == null && form.way != ProxyType.NONE) radioString(R.string.edit_picked, foreign(ending), form.way.word()) else null,
        if (form.way == ProxyType.TOR && torOfApp) radioString(R.string.edit_tor_of_app) else null,
        if (form.way == ProxyType.I2P) radioString(R.string.edit_i2p_app) else null
    )
    if (words.isNotEmpty()) RadioText(
        words.joinToString(" "), Modifier.padding(horizontal = 2.dp).semantics { liveRegion = LiveRegionMode.Polite }, RadioType.meta, c.ink2
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(title: Int, options: List<T>, chosen: T, name: @Composable (T) -> String, onChoose: (T) -> Unit) = Column {
    RadioText(radioString(title), Modifier.padding(start = 2.dp, top = 4.dp), RadioType.small, RadioTheme.colors.ink2)
    FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
        options.forEach { ChoiceChip(name(it), it == chosen, { onChoose(it) }) }
    }
}
