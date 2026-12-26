package com.anas.pulsedialer

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pulse_prefs", Context.MODE_PRIVATE)

    var autoRecord: Boolean
        get() = sp.getBoolean("auto_record", false)
        set(value) = sp.edit().putBoolean("auto_record", value).apply()
}
