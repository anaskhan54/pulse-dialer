package com.anas.pulsedialer.call

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.util.Log

/**
 * Plays a short double-beep in the earpiece (STREAM_VOICE_CALL) when a call-waiting
 * call starts ringing while another call is active/held, and repeats every 10s until
 * the waiting call is answered or rejected.
 */
object CallWaitingTone {
    private const val TAG = "PulseTone"
    private const val REPEAT_MS = 10_000L

    private val main = Handler(Looper.getMainLooper())
    private var toneGen: ToneGenerator? = null

    @Volatile
    private var active = false

    @Volatile
    private var waitingKey = 0

    private val secondBeep = Runnable {
        if (!active) return@Runnable
        try {
            toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
        } catch (_: Exception) {
        }
    }

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            beep()
            main.postDelayed(this, REPEAT_MS)
        }
    }

    fun update() {
        val ringing = CallManager.ringingCall()
        val otherInCall = if (ringing != null) {
            CallManager.liveCalls().firstOrNull { it !== ringing && it.state == Call.STATE_ACTIVE }
                ?: CallManager.liveCalls().firstOrNull { it !== ringing && it.state == Call.STATE_HOLDING }
        } else {
            null
        }
        val should = ringing != null && otherInCall != null

        if (should && ringing != null) {
            val key = System.identityHashCode(ringing)
            if (!active || waitingKey != key) {
                active = true
                waitingKey = key
                main.removeCallbacks(repeatRunnable)
                beep()
                main.postDelayed(repeatRunnable, REPEAT_MS)
            }
        } else if (active) {
            active = false
            waitingKey = 0
            main.removeCallbacks(repeatRunnable)
            main.removeCallbacks(secondBeep)
            try {
                toneGen?.release()
            } catch (_: Exception) {
            }
            toneGen = null
        }
    }

    private fun beep() {
        try {
            main.removeCallbacks(secondBeep)
            val tg = toneGen ?: ToneGenerator(AudioManager.STREAM_VOICE_CALL, 85).also { toneGen = it }
            Log.i(TAG, "call-waiting beep")
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            main.postDelayed(secondBeep, 240)
        } catch (e: Exception) {
            Log.w(TAG, "unable to play call-waiting tone", e)
        }
    }
}
