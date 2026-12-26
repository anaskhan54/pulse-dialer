package com.anas.pulsedialer

import java.io.File

data class Contact(
    val rowId: Long,
    val contactId: Long,
    val name: String,
    val number: String,
    val type: Int,
    val label: String?,
    val normalized: String,
)

data class CallEntry(
    val id: Long,
    val number: String,
    val cachedName: String?,
    val type: Int,
    val date: Long,
    val duration: Long,
)

data class RecordingItem(
    val file: File,
    val number: String,
    val name: String?,
    val durationMs: Long,
    val size: Long,
    val date: Long,
) {
    val title: String
        get() = when {
            name != null && name != number -> "$name · $number"
            number.isNotBlank() -> number
            else -> "Call recording"
        }
}
