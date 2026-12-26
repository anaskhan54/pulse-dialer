package com.anas.pulsedialer.call

import android.app.Activity
import android.os.Bundle

/**
 * Invisible trampoline used by the Answer action on the incoming-call notification.
 * Answering from a notification leaves the user in whatever app they were using:
 * no full-screen activity is launched here. Instead the ongoing-call notification
 * (with timer, Mute, Speaker and Hang up controls) is shown by the foreground
 * service. Tapping that notification opens the full in-call screen.
 */
class CallActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            ACTION_ANSWER -> {
                CallManager.answer()
                NotificationController.onAnswerFromNotification(this)
            }
            ACTION_DECLINE -> CallManager.reject()
        }
        finish()
    }

    companion object {
        const val ACTION_ANSWER = "com.anas.pulsedialer.action.ANSWER"
        const val ACTION_DECLINE = "com.anas.pulsedialer.action.DECLINE_ACTIVITY"
    }
}
