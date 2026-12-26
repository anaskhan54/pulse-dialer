package com.anas.pulsedialer.ui

import android.app.Activity
import android.app.AlertDialog
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import com.anas.pulsedialer.R

/** Asks the user to type what the AI should do on a call. */
fun instructionDialog(
    activity: Activity,
    action: String,
    title: String = "What should the AI do?",
    onText: (String) -> Unit,
): AlertDialog {
    val input = EditText(activity).apply {
        hint = "e.g. Pucho BGMI kab khelne aayega"
        setTextColor(activity.color(R.color.text_primary))
        setHintTextColor(activity.color(R.color.text_tertiary))
        maxLines = 4
    }
    val box = FrameLayout(activity).apply {
        setPadding(activity.dp(20), activity.dp(8), activity.dp(20), 0)
        addView(input)
    }
    val dialog = AlertDialog.Builder(activity, R.style.DialogTheme)
        .setTitle(title)
        .setView(box)
        .setPositiveButton(action, null)
        .setNegativeButton("Cancel", null)
        .create()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val text = input.text.toString().trim().take(1000)
        if (text.isEmpty()) {
            input.error = "Type an instruction"
        } else {
            dialog.dismiss()
            onText(text)
        }
    }
    input.requestFocus()
    return dialog
}
