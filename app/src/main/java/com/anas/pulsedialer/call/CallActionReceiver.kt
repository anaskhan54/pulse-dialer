package com.anas.pulsedialer.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles notification call actions (decline / hang up) without opening an activity. */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_DECLINE -> CallManager.reject()
            ACTION_HANGUP -> CallManager.hangup()
            ACTION_TOGGLE_MUTE -> CallManager.toggleMute()
            ACTION_TOGGLE_SPEAKER -> CallManager.toggleSpeaker()
        }
    }

    companion object {
        const val ACTION_DECLINE = "com.anas.pulsedialer.action.DECLINE"
        const val ACTION_HANGUP = "com.anas.pulsedialer.action.HANGUP"
        const val ACTION_TOGGLE_MUTE = "com.anas.pulsedialer.action.TOGGLE_MUTE"
        const val ACTION_TOGGLE_SPEAKER = "com.anas.pulsedialer.action.TOGGLE_SPEAKER"
    }
}
