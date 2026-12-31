package com.opensource.i2pradio.ui.parts

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Recovery

/** The keyboard is asked not to learn from what is typed in here. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Unlearned(isNeeded: () -> Boolean = { true }, content: @Composable () -> Unit) = InterceptPlatformTextInput({ request, next ->
    if (!isNeeded()) next.startInputMethod(request) else next.startInputMethod(PlatformTextInputMethodRequest { info ->
        request.createInputConnection(info).also { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
    })
}, content)

/** The same for names, addresses and what is searched, while the library is encrypted. */
@Composable
internal fun UnlearnedIfEncrypted(content: @Composable () -> Unit) {
    val context = LocalContext.current
    Unlearned({ LibraryLock.isEncrypted(context) }, content)
}

/** A password of the app. [onDone] is null if another field follows. */
@Composable
internal fun PasswordInput(
    label: String, value: String, onChange: (String) -> Unit, seen: Boolean, modifier: Modifier = Modifier, error: String? = null,
    /** For the text itself. */
    field: Modifier = Modifier, onDone: (() -> Unit)? = null, minHeight: Dp = 58.dp
) = Unlearned {
    RadioField(
        label, value, onChange, modifier, error,
        KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
        if (seen) VisualTransformation.None else PasswordVisualTransformation(),
        actions = if (onDone == null) KeyboardActions.Default else KeyboardActions(onDone = { onDone() }),
        field = field, leftToRight = true, minHeight = minHeight
    )
}

/** The recovery code, typed from paper: it can be seen, in the groups in which it was shown, and all of it. */
@Composable
internal fun CodeInput(label: String, value: String, onChange: (String) -> Unit, error: String?, field: Modifier) = Unlearned {
    RadioField(
        label, value, { onChange(Recovery.clean(it)) }, error = error,
        // The kind for passwords is the only one without suggestions on every keyboard.
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
        visual = ::inGroups, singleLine = false, field = field, leftToRight = true
    )
}

private const val GROUP = 4

internal fun inGroups(text: AnnotatedString) = TransformedText(AnnotatedString(text.text.chunked(GROUP).joinToString(" ")), object : OffsetMapping {
    override fun originalToTransformed(offset: Int) = offset + (offset - 1).coerceAtLeast(0) / GROUP
    override fun transformedToOriginal(offset: Int) = (offset - offset / (GROUP + 1)).coerceAtMost(text.length)
})

/** Shows what was typed in all fields of a page. */
@Composable
internal fun ShowPasswords(seen: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) =
    ActionChip(radioString(if (seen) R.string.edit_hide_password else R.string.edit_show_password), { onChange(!seen) }, modifier)
