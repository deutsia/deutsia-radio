package com.opensource.i2pradio.ui

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import com.google.android.material.R as Material
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/** @param action closes the dialog itself, which may first have to say what is wrong */
internal class Choice(@StringRes val text: Int, val action: (AlertDialog) -> Unit)

/**
 * A question that shows all of its choices, also with large text: there the title and the buttons scroll with the rest,
 * because beside them no room would be left for one of them.
 *
 * @param message can be empty
 * @param choices the first one is what the dialog is about. Up to three.
 * @param isSecret no picture of it may be made
 */
internal fun showChoices(
    context: Context, @StringRes title: Int?, message: String, choices: List<Choice>, fields: List<View> = emptyList(),
    isCancelable: Boolean = true, isSecret: Boolean = false
): AlertDialog {
    val isLarge = context.resources.configuration.fontScale > 1.3f
    val gap = (8 * context.resources.displayMetrics.density).toInt()
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(3 * gap, if (isLarge) 2 * gap else gap, 3 * gap, if (isLarge) gap else 0)
    }
    fun add(text: String, style: Int, color: Int) = TextView(context).apply {
        setTextAppearance(style)
        setTextColor(MaterialColors.getColor(context, color, currentTextColor))
        this.text = text
        setPadding(0, 0, 0, gap)
        content.addView(this)
    }
    if (isLarge && title != null) {
        ViewCompat.setAccessibilityHeading(add(context.getString(title), Material.style.TextAppearance_Material3_TitleLarge, Material.attr.colorOnSurface), true)
    }
    if (message.isNotEmpty() && (isLarge || fields.isNotEmpty())) add(message, Material.style.TextAppearance_Material3_BodyMedium, Material.attr.colorOnSurfaceVariant)
    fields.forEach(content::addView)

    val builder = MaterialAlertDialogBuilder(context).setCancelable(isCancelable)
    if (isLarge || fields.isNotEmpty()) builder.setView(ScrollView(context).apply {
        addView(content)
        isScrollbarFadingEnabled = false
    }) else builder.setMessage(message)
    if (isLarge) builder.setBackgroundInsetTop(2 * gap).setBackgroundInsetBottom(2 * gap) else {
        title?.let(builder::setTitle)
        choices.getOrNull(0)?.let { builder.setPositiveButton(it.text, null) }
        choices.getOrNull(1)?.let { builder.setNegativeButton(it.text, null) }
        choices.getOrNull(2)?.let { builder.setNeutralButton(it.text, null) }
    }
    val dialog = builder.create()
    if (isLarge) for (choice in choices) {
        content.addView(MaterialButton(context, null, Material.attr.borderlessButtonStyle).apply {
            setText(choice.text)
            setOnClickListener { choice.action(dialog) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    if (isSecret) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    dialog.show()
    if (!isLarge) {
        // Long texts of some languages: several lines instead of being cut off
        dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.wrap()
        val buttons = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
        for ((which, choice) in buttons.zip(choices)) dialog.getButton(which).run {
            wrap()
            // Set like this it does not close the dialog
            setOnClickListener { choice.action(dialog) }
        }
    }
    return dialog
}

internal fun passwordField(context: Context, @StringRes hint: Int) = TextInputLayout(context).apply {
    this.hint = context.getString(hint)
    endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
    addView(TextInputEditText(context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        // Android shows passwords, and with them the hint, in a monospaced font
        typeface = Typeface.DEFAULT
    })
}

/** What was typed. Not as a String, which stays in memory. Whoever takes it wipes it. */
internal fun passwordOf(input: EditText?): CharArray {
    val text = input?.text ?: return CharArray(0)
    return CharArray(text.length) { text[it] }
}

internal fun List<CharArray>.wipe() = forEach { it.fill('\u0000') }

private fun TextView.wrap() {
    isSingleLine = false
    maxLines = Int.MAX_VALUE
    ellipsize = null
}
