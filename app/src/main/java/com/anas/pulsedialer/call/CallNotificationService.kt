package com.anas.pulsedialer.call

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log

/**
 * Foreground service (type phoneCall) that hosts the ongoing-call CallStyle
 * notification while a call is in progress and the in-call screen is not in the
 * foreground. Android 14+ only allows CallStyle ongoing notifications when they
 * are attached to a foreground service.
 *
 * Note: this service always calls startForeground() before doing anything else,
 * even if the call disappeared in the meantime, to avoid
 * ForegroundServiceDidNotStartInTimeException.
 */
class CallNotificationService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = NotificationController.buildOngoingNotification(this)
            ?: NotificationController.buildStoppedForegroundNotification(this)
        try {
            startForeground(
                NotificationController.ID_ONGOING,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL,
            )
            NotificationController.onOngoingServiceStarted()
            if (!NotificationController.shouldKeepOngoingService()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        } catch (e: Exception) {
            Log.e("PulseCallFgs", "startForeground failed", e)
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        NotificationController.onOngoingServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
