package com.anas.pulsedialer.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.provider.CallLog
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun Context.color(id: Int): Int = getColor(id)

fun roundedDrawable(color: Int, radiusPx: Float, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radiusPx
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }
}

fun ovalDrawable(color: Int, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }
}

fun ovalRipple(rippleColor: Int = 0x55FFFFFF): RippleDrawable {
    val mask = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
    return RippleDrawable(ColorStateList.valueOf(rippleColor), ColorDrawable(Color.TRANSPARENT), mask)
}

fun roundedRipple(radiusPx: Float, rippleColor: Int = 0x33FFFFFF): RippleDrawable {
    val mask = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = radiusPx; setColor(Color.WHITE) }
    return RippleDrawable(ColorStateList.valueOf(rippleColor), ColorDrawable(Color.TRANSPARENT), mask)
}

fun formatCallTime(millis: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = millis }
    val now = Calendar.getInstance()
    val sameYear = cal.get(Calendar.YEAR) == now.get(Calendar.YEAR)
    val sameDay = sameYear && cal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
    val yesterday = now.clone() as Calendar
    yesterday.add(Calendar.DAY_OF_YEAR, -1)
    if (cal.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR) &&
        cal.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR)
    ) return "Yesterday"
    if (sameYear) return SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(millis))
    return SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(millis))
}

fun formatDurationShort(seconds: Long): String {
    if (seconds < 60) return "${seconds}s"
    val m = seconds / 60
    val s = seconds % 60
    if (m >= 60) return String.format(Locale.US, "%dh %dm", m / 60, m % 60)
    return "${m}m ${s}s"
}

fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}

fun callTypeLabel(type: Int): String = when (type) {
    CallLog.Calls.INCOMING_TYPE -> "Incoming"
    CallLog.Calls.OUTGOING_TYPE -> "Outgoing"
    CallLog.Calls.MISSED_TYPE -> "Missed"
    CallLog.Calls.REJECTED_TYPE -> "Declined"
    CallLog.Calls.VOICEMAIL_TYPE -> "Voicemail"
    CallLog.Calls.BLOCKED_TYPE -> "Blocked"
    CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "Answered elsewhere"
    else -> "Call"
}

private val TEL_EXT_PARAM = Regex(";ext=([0-9]+)", RegexOption.IGNORE_CASE)
private val TEL_PARAM = Regex(";[a-z][a-z0-9-]*=[^;]*", RegexOption.IGNORE_CASE)
private val EXTENSION = Regex(
    "(?<=[0-9)\\s.])\\s*(?:extension|extn|ext|x)\\.?[\\s:]*([0-9]+)\\s*$", RegexOption.IGNORE_CASE
)
private val PAUSE_LETTER = Regex("(?<=[0-9*#])[pP](?=[0-9*#])")
private val WAIT_LETTER = Regex("(?<=[0-9*#])[wW](?=[0-9*#])")

private fun keypadDigit(ch: Char): Char? = when (ch.uppercaseChar()) {
    in 'A'..'C' -> '2'
    in 'D'..'F' -> '3'
    in 'G'..'I' -> '4'
    in 'J'..'L' -> '5'
    in 'M'..'O' -> '6'
    in 'P'..'S' -> '7'
    in 'T'..'V' -> '8'
    in 'W'..'Z' -> '9'
    else -> null
}

/**
 * Turns a stored or typed number into something diallable. Pauses (',') and waits (';')
 * are kept, extensions become a wait, and vanity letters become keypad digits.
 */
fun sanitizeDialInput(raw: String): String {
    // Nothing to dial in e.g. "Unknown" or a SIP address.
    if (raw.none { it.isDigit() || it == '*' || it == '#' } || '@' in raw) return ""
    val text = raw
        .replace(TEL_EXT_PARAM, ";$1")
        .replace(TEL_PARAM, "")
        .replace(EXTENSION, ";$1")
        .replace(PAUSE_LETTER, ",")
        .replace(WAIT_LETTER, ";")
    val sb = StringBuilder(text.length)
    for (ch in text) {
        when {
            ch == '+' || ch == '*' || ch == '#' || ch == ',' || ch == ';' -> sb.append(ch)
            ch.isDigit() -> sb.append(Character.digit(ch, 10))
            else -> keypadDigit(ch)?.let { sb.append(it) }
        }
    }
    return sb.toString().trim(',', ';')
}

/** The part of a sanitized number that is actually dialled, without pause/wait digits. */
fun networkPart(sanitized: String): String = sanitized.takeWhile { it != ',' && it != ';' }
