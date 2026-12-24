package com.opensource.i2pradio.ui.parts

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.theme.radioString

/** A password of the app. [onDone] is null if another field follows. */
@Composable
internal fun PasswordInput(
    label: String, value: String, onChange: (String) -> Unit, seen: Boolean, modifier: Modifier = Modifier, error: String? = null,
    /** For the text itself. */
    field: Modifier = Modifier, onDone: (() -> Unit)? = null, minHeight: Dp = 58.dp
) = RadioField(
    label, value, onChange, modifier, error,
    KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
    if (seen) VisualTransformation.None else PasswordVisualTransformation(),
    actions = if (onDone == null) KeyboardActions.Default else KeyboardActions(onDone = { onDone() }),
    field = field, leftToRight = true, minHeight = minHeight
)

/** Shows what was typed in all fields of a page. */
@Composable
internal fun ShowPasswords(seen: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) =
    ActionChip(radioString(if (seen) R.string.edit_hide_password else R.string.edit_show_password), { onChange(!seen) }, modifier)
