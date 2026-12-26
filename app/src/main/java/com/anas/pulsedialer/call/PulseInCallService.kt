package com.anas.pulsedialer.call

import android.annotation.TargetApi
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.InCallService
import android.util.Log

class PulseInCallService : InCallService() {
    private val handler = Handler(Looper.getMainLooper())

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            CallManager.onCallStateChanged(call, state)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            CallManager.onUpdated()
        }

        override fun onPostDialWait(call: Call, remainingPostDialSequence: String) {
            CallManager.onPostDialWait(call, remainingPostDialSequence)
        }
    }

    override fun onCreate() {
        super.onCreate()
        CallManager.attach(this)
    }

    override fun onDestroy() {
        CallManager.getCalls().forEach {
            try {
                it.unregisterCallback(callback)
            } catch (_: Exception) {
            }
        }
        CallManager.detach(this)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        call.registerCallback(callback, handler)
        CallManager.addCall(call)
    }

    override fun onCallRemoved(call: Call) {
        try {
            call.unregisterCallback(callback)
        } catch (_: Exception) {
        }
        CallManager.removeCall(call)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        CallManager.onAudioState(audioState)
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        AudioRoutes.onEndpoints(availableEndpoints)
        CallManager.onUpdated()
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        AudioRoutes.onCurrentEndpoint(callEndpoint)
        CallManager.onUpdated()
    }

    override fun onMuteStateChanged(muted: Boolean) {
        CallManager.onMuteChanged(muted)
    }

    override fun onBringToForeground(showDialpad: Boolean) {
        try {
            val intent = Intent(this, InCallActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            ).putExtra(InCallActivity.EXTRA_SHOW_DIALPAD, showDialpad)
            startActivity(intent)
        } catch (e: Exception) {
            Log.e("PulseInCallService", "onBringToForeground failed", e)
        }
    }
}
