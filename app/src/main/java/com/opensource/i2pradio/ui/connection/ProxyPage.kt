package com.opensource.i2pradio.ui.connection

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.ui.library.RedButton
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ConnectedGroup
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.title
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.launch

/** The proxy of the user. [hasProxy] tells whether one is saved, whatever is typed here. */
@Composable
internal fun ProxyPage(model: ConnectionModel, rule: AppRule, hasProxy: Boolean): Unit = ConnectionFrame(
    R.string.conn_my_proxy, model.scroll ?: return, { model.goBack() }
) {
    val app = LocalContext.current.applicationContext
    val form = model.form
    val focus = remember { ProxyField.entries.associateWith { FocusRequester() } }
    LaunchedEffect(model.tries) {
        if (model.tries > 0) model.errors.keys.minOrNull()?.let { runCatching { focus.getValue(it).requestFocus() } }
    }
    var picksLogin by rememberSaveable { mutableStateOf(false) }
    var asksToClear by rememberSaveable { mutableStateOf(false) }
    val large = LocalDensity.current.fontScale >= 1.4f
    val muted = RadioTheme.colors.ink2
    val blocks = radioString(R.string.conn_proxy_blocks, radioString(rule.title))

    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp), Arrangement.spacedBy(10.dp)) {
        if (rule.usesProxy && !hasProxy) Note(blocks, warning = true)
        ConnectedGroup(
            ProxyProtocol.entries.map { it.name }, form.protocol.ordinal, { model.change(form.copy(protocol = ProxyProtocol.entries[it])) },
            Modifier.fillMaxWidth(), fill = true
        )
        SideBySide(large, 2.3f, { modifier ->
            RadioField(
                radioString(R.string.conn_host), form.host, { model.change(form.copy(host = it)) }, modifier.testTag("host"),
                model.errors[ProxyField.HOST]?.let { radioString(it) },
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                field = Modifier.focusRequester(focus.getValue(ProxyField.HOST)), leftToRight = true
            )
        }) { modifier ->
            RadioField(
                radioString(R.string.edit_port), form.port, { model.change(form.copy(port = it)) }, modifier.testTag("port"),
                model.errors[ProxyField.PORT]?.let { radioString(it) },
                KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                field = Modifier.focusRequester(focus.getValue(ProxyField.PORT)), leftToRight = true
            )
        }
        if (form.protocol == ProxyProtocol.SOCKS4) Socks4Note()
        if (form.protocol == ProxyProtocol.HTTPS) RadioText(radioString(R.string.conn_https), Modifier.padding(horizontal = 6.dp), RadioType.meta, muted)
        RadioField(
            radioString(R.string.hint_username_optional), form.user, { model.change(form.copy(user = it)) }, Modifier.testTag("user"),
            keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), leftToRight = true
        )
        var seen by remember { mutableStateOf(false) }
        RadioField(
            radioString(R.string.hint_password_optional), form.password.orEmpty(), { model.change(form.copy(password = it)) }, Modifier.testTag("password"),
            keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            visual = if (seen) VisualTransformation.None else PasswordVisualTransformation(), leftToRight = true
        )
        if (form.password == null) RadioText(radioString(R.string.proxy_password_unreadable), Modifier.padding(horizontal = 6.dp), RadioType.meta, muted)
        if (!form.password.isNullOrEmpty()) ActionChip(radioString(if (seen) R.string.edit_hide_password else R.string.edit_show_password), { seen = !seen })
        val timeout = @Composable { modifier: Modifier ->
            RadioField(
                radioString(R.string.conn_give_up), form.timeout, { model.change(form.copy(timeout = it)) }, modifier.testTag("timeout"),
                model.errors[ProxyField.TIMEOUT]?.let { radioString(it) },
                KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                field = Modifier.focusRequester(focus.getValue(ProxyField.TIMEOUT)), leftToRight = true
            )
        }
        if (!asksForLoginWay(form.protocol, form.user, form.password.orEmpty())) timeout(Modifier.fillMaxWidth())
        else SideBySide(large, 0.75f, { modifier ->
            Row(
                modifier.fillMaxWidth().clip(RadioShapes.field).background(RadioTheme.colors.panel)
                    .clickable(role = Role.DropdownList) { picksLogin = true }
                    .heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    RadioText(radioString(R.string.conn_sign_in), style = RadioType.small, color = muted)
                    RadioText(radioString(form.auth.label), style = RadioType.body.copy(fontWeight = RadioType.rowName.fontWeight))
                }
                Glyph(RadioIcons.down, 16.dp)
            }
        }, timeout)

        val check = model.checkOfForm()
        ListLine(
            radioString(R.string.conn_test), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            detail = when {
                rule.needsTor -> radioString(R.string.conn_test_not_now, radioString(rule.title))
                model.checking != null -> radioString(R.string.conn_testing)
                check != null -> check.says.text()
                else -> radioString(R.string.conn_test_detail, ProxyCheck.HOST)
            },
            trailing = if (rule.needsTor || model.checking != null) null else {
                { ActionChip(radioString(R.string.conn_test), model::check, Modifier.testTag("test")) }
            }
        )
        // Without a proxy the note at the top has said it.
        if (hasProxy || !rule.usesProxy) RadioText(
            radioString(if (rule.usesProxy) R.string.conn_saving_used else R.string.conn_saving),
            Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp), RadioType.meta, muted
        )
        val saved = radioString(R.string.toast_custom_proxy_saved)
        val notSaved = radioString(R.string.auth_error_password_not_saved)
        PrimaryButton(radioString(R.string.button_save), {
            if (model.save()) appScope.launch {
                if (model.passwordSaved) showToast(app, saved) else showToast(app, notSaved, isFailure = true)
            }
        }, Modifier.fillMaxWidth().testTag("save"))
        SecondaryButton(radioString(R.string.conn_clear), { asksToClear = true }, Modifier.fillMaxWidth())
    }

    if (picksLogin) RadioSheet(radioString(R.string.conn_sign_in), { picksLogin = false }) {
        Column(Modifier.selectableGroup()) {
            LOGIN_WAYS.forEach {
                ListChoice(radioString(it.label), it == form.auth.inEffect, { model.change(form.copy(auth = it)); picksLogin = false })
            }
        }
    }
    if (asksToClear) RadioSheet(radioString(R.string.conn_clear_title), { asksToClear = false }) {
        RadioText(
            radioString(R.string.conn_clear_detail) + if (rule.usesProxy) " $blocks" else "", Modifier.padding(bottom = 16.dp)
        )
        RedButton(radioString(R.string.conn_clear), RadioIcons.trash) { model.clear(); asksToClear = false }
        SecondaryButton(radioString(R.string.button_cancel), { asksToClear = false }, Modifier.fillMaxWidth().padding(top = 10.dp))
    }
    if (model.asksToDiscard) RadioSheet(radioString(R.string.edit_discard_title), model::keepEditing) {
        PrimaryButton(radioString(R.string.edit_keep), model::keepEditing, Modifier.fillMaxWidth().padding(bottom = 10.dp))
        RedButton(radioString(R.string.edit_discard), null, model::discard)
    }
}

/** SOCKS4 has no field for a name, so OkHttp and the socks of Android never use it: they ask for SOCKS5 or give up. */
@Composable
fun Socks4Note() = Note(radioString(R.string.conn_socks4), lead = radioString(R.string.conn_socks4_lead), warning = true)

/** Two fields, one under the other when the words are large. */
@Composable
private fun SideBySide(stacked: Boolean, firstWeight: Float, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (stacked) {
        first(Modifier)
        second(Modifier)
    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        first(Modifier.weight(firstWeight))
        second(Modifier.weight(1f))
    }
}
