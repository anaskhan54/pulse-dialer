package com.anas.pulsedialer.ui

import android.app.Activity
import android.app.Dialog
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.anas.pulsedialer.R

class MenuAction(val icon: Int, val label: String, val run: () -> Unit)

/** Bottom sheet with what can be done with a person or number. */
fun numberMenu(activity: Activity, contactId: Long, name: String, number: String, actions: List<MenuAction>): Dialog {
    val dialog = Dialog(activity, R.style.DialogTheme)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    fun text(value: String, size: Float, colorId: Int) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(activity.color(colorId))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    val sheet = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, activity.dp(18), 0, activity.dp(10))
        background = roundedDrawable(activity.color(R.color.surface), activity.dp(24).toFloat())
        clipToOutline = true
    }
    val names = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(name, 18f, R.color.text_primary))
        if (number != name) addView(text(number, 14f, R.color.text_secondary))
    }
    sheet.addView(LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(20), 0, activity.dp(20), activity.dp(12))
        addView(AvatarView(activity).apply { bind(contactId, name) }, LinearLayout.LayoutParams(activity.dp(46), activity.dp(46)))
        addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = activity.dp(14) })
    })
    for (action in actions) {
        sheet.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(32), 0, activity.dp(20), 0)
            background = roundedRipple(0f)
            addView(ImageView(activity).apply {
                setImageResource(action.icon)
                setColorFilter(activity.color(R.color.accent))
            }, LinearLayout.LayoutParams(activity.dp(22), activity.dp(22)))
            addView(text(action.label, 16f, R.color.text_primary), LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = activity.dp(26) })
            setOnClickListener {
                dialog.dismiss()
                action.run()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(54)))
    }
    dialog.setContentView(sheet)
    dialog.setCanceledOnTouchOutside(true)
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(Gravity.BOTTOM)
        attributes = attributes.apply { y = activity.dp(16) }
        setLayout(activity.resources.displayMetrics.widthPixels - activity.dp(24), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    return dialog
}
