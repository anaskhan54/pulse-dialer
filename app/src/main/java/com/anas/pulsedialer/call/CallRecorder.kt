package com.anas.pulsedialer.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import com.anas.pulsedialer.PulseApp
import com.anas.pulsedialer.rec.RecordingManager

/**
 * Decides which call is recorded. Driven by call state rather than by the in-call
 * screen, so it works however the call was answered. Each recording only ever covers
 * one call: switching calls ends one file and, if wanted, starts another.
 * Main thread only.
 */
object CallRecorder {
    private const val START_DELAY_MS = 350L

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null

    /** Calls the user started recording by hand. */
    private val requested = HashSet<Int>()

    /** Calls the user stopped recording, or whose recording failed. */
    private val declined = HashSet<Int>()
    private var scheduledFor = 0

    fun init(context: Context) {
        appContext = context.applicationContext
        RecordingManager.addListener { CallManager.onUpdated() }
    }

    private fun key(call: Call) = System.identityHashCode(call)

    fun startByUser(context: Context, call: Call) {
        declined.remove(key(call))
        requested.add(key(call))
        RecordingManager.start(context, numberFor(call), key(call))
    }

    fun stopByUser() {
        val k = RecordingManager.recordingCallKey
        requested.remove(k)
        declined.add(k)
        RecordingManager.stop()
    }

    fun update() {
        val live = CallManager.liveCalls()
        val keys = live.map { key(it) }.toSet()
        requested.retainAll(keys)
        declined.retainAll(keys)

        val state = RecordingManager.state
        if (state == RecordingManager.State.RECORDING || state == RecordingManager.State.STARTING) {
            val recorded = live.firstOrNull { key(it) == RecordingManager.recordingCallKey }
            val otherTalking = live.any {
                it !== recorded && (it.state == Call.STATE_ACTIVE || it.state == Call.STATE_DIALING)
            }
            // The line now carries another call; do not put it in this call's file.
            if (recorded != null && recorded.state == Call.STATE_HOLDING && otherTalking) RecordingManager.stop()
            return
        }
        if (state != RecordingManager.State.IDLE) return

        val failed = RecordingManager.takeFailedCallKey()
        if (failed != 0 && failed in keys) {
            requested.remove(failed)
            declined.add(failed)
        }
        val target = wanted() ?: return
        if (scheduledFor == key(target)) return
        scheduledFor = key(target)
        // Give the audio path a moment to settle after the call connects.
        main.postDelayed({
            scheduledFor = 0
            val ctx = appContext
            val now = wanted()
            if (ctx != null && now != null && RecordingManager.state == RecordingManager.State.IDLE) {
                RecordingManager.start(ctx, numberFor(now), key(now))
            }
        }, START_DELAY_MS)
    }

    private fun wanted(): Call? {
        val ctx = appContext ?: return null
        if (!RecordingManager.isPrivilegedRecordingAvailable(ctx)) return null
        val active = CallManager.liveCalls().firstOrNull { it.state == Call.STATE_ACTIVE } ?: return null
        val k = key(active)
        val want = k !in declined && (k in requested || PulseApp.get(ctx).prefs.autoRecord)
        return active.takeIf { want }
    }

    private fun numberFor(call: Call): String = try {
        call.details?.handle?.schemeSpecificPart?.trim().orEmpty()
    } catch (_: Exception) {
        ""
    }
}
