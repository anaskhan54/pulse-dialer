package com.anas.pulsedialer.call

import android.content.Context
import android.os.PowerManager
import android.telecom.CallAudioState
import android.util.Log

/** Turns the screen off while the phone is held to the ear during an earpiece call. */
object ProximityLock {
    private var lock: PowerManager.WakeLock? = null

    fun init(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java) ?: return
        if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
        lock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "PulseDialer:proximity")
            .apply { setReferenceCounted(false) }
    }

    fun update() {
        val l = lock ?: return
        val inCall = CallManager.ongoingCall() != null
        val earpiece = CallManager.audioState?.route == CallAudioState.ROUTE_EARPIECE
        try {
            if (inCall && earpiece) {
                if (!l.isHeld) l.acquire()
            } else if (l.isHeld) {
                // When the call ends at the ear, keep the screen off until the phone is moved away.
                l.release(if (inCall) 0 else PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
        } catch (e: Exception) {
            Log.w("PulseProximity", "proximity lock failed", e)
        }
    }
}
