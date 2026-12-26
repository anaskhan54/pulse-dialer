package com.anas.pulsedialer.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager

/**
 * Telecom hands missed-call notifications to a default dialer that declares this
 * receiver, instead of also posting its own. Live missed calls are already posted by
 * [NotificationController]; this covers the rest (e.g. unread ones after a reboot).
 */
class MissedCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TelecomManager.ACTION_SHOW_MISSED_CALLS_NOTIFICATION) return
        val count = intent.getIntExtra(TelecomManager.EXTRA_NOTIFICATION_COUNT, 0)
        val number = intent.getStringExtra(TelecomManager.EXTRA_NOTIFICATION_PHONE_NUMBER)
        NotificationController.onSystemMissedCalls(count, number)
    }
}
