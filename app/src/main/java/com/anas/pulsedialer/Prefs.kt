package com.anas.pulsedialer

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pulse_prefs", Context.MODE_PRIVATE)

    /** The AI talks in the voice installed on this phone, if there is one, instead of its own. */
    var changedAiVoice: Boolean
        get() = sp.getBoolean("changed_ai_voice", true)
        set(value) = sp.edit().putBoolean("changed_ai_voice", value).apply()

    var autoRecord: Boolean
        get() = sp.getBoolean("auto_record", false)
        set(value) = sp.edit().putBoolean("auto_record", value).apply()
}
