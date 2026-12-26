package com.anas.pulsedialer.call

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.VideoProfile
import android.widget.Toast
import com.anas.pulsedialer.agent.CallAgent
import com.anas.pulsedialer.rec.RecordingManager
import java.util.concurrent.CopyOnWriteArrayList

/** Shared state between PulseInCallService (bound by Telecom), the activities and notifications. */
object CallManager {
    fun interface Listener {
        fun onCallStateChanged()
    }

    private class CallMeta {
        var ringingSeen = false
        var answered = false
        var rejected = false
        var missedPosted = false
        var endReported = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val calls = ArrayList<Call>()
    private val metas = HashMap<Int, CallMeta>()
    private val callStarts = HashMap<Int, Long>()
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    private var service: PulseInCallService? = null

    @Volatile
    var audioState: CallAudioState? = null

    @Volatile
    var speakerOn: Boolean = false

    @Volatile
    private var mutedFlag: Boolean = false

    @Volatile
    private var lastNonSpeakerRoute: Int = CallAudioState.ROUTE_EARPIECE

    @Volatile
    var activeSince: Long = 0L
        private set

    /** Digits after a ';' in the dialled number, waiting for the user to confirm sending. */
    var postDialWait: Pair<Call, String>? = null
        private set

    fun onPostDialWait(call: Call, remaining: String) {
        postDialWait = (call to remaining).takeIf { remaining.isNotEmpty() }
        postNotify()
    }

    fun continuePostDial(send: Boolean) {
        val (call, _) = postDialWait ?: return
        postDialWait = null
        try {
            call.postDialContinue(send)
        } catch (_: Exception) {
        }
    }

    fun addListener(l: Listener) = listeners.addIfAbsent(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    private fun key(call: Call): Int = System.identityHashCode(call)

    private fun metaFor(call: Call): CallMeta = metas.getOrPut(key(call)) { CallMeta() }

    private fun postNotify() {
        main.post {
            updateTimer(primaryCall())
            NotificationController.onCallStateChanged()
            CallWaitingTone.update()
            ProximityLock.update()
            val liveKeys = getCalls()
                .filter { it.state != Call.STATE_DISCONNECTED && it.state != Call.STATE_DISCONNECTING }
                .map { key(it) }
                .toSet()
            RecordingManager.stopIfCallGone(liveKeys)
            CallRecorder.update()
            CallAgent.update()
            listeners.forEach { it.onCallStateChanged() }
        }
    }

    fun attach(s: PulseInCallService) {
        service = s
        synchronized(calls) { calls.clear() }
        metas.clear()
        callStarts.clear()
        audioState = null
        AudioRoutes.reset()
        lastNonSpeakerRoute = CallAudioState.ROUTE_EARPIECE
        speakerOn = false
        mutedFlag = false
        activeSince = 0L
    }

    fun detach(s: PulseInCallService? = null) {
        if (s != null && service !== s) return
        service = null
        synchronized(calls) { calls.clear() }
        metas.clear()
        callStarts.clear()
        audioState = null
        AudioRoutes.reset()
        lastNonSpeakerRoute = CallAudioState.ROUTE_EARPIECE
        speakerOn = false
        mutedFlag = false
        activeSince = 0L
        postNotify()
    }

    /** Tells the user why a call failed; the in-call screen closes as soon as it ends. */
    private fun reportFailure(call: Call, meta: CallMeta) {
        if (meta.endReported) return
        val cause = call.details?.disconnectCause ?: return
        val fallback = when (cause.code) {
            DisconnectCause.BUSY -> "Line busy"
            DisconnectCause.ERROR, DisconnectCause.RESTRICTED -> "Call failed"
            else -> return
        }
        meta.endReported = true
        val text = cause.description?.takeIf { it.isNotBlank() }
            ?: cause.label?.takeIf { it.isNotBlank() }
            ?: fallback
        service?.let { Toast.makeText(it.applicationContext, text, Toast.LENGTH_LONG).show() }
    }

    private fun maybePostMissed(call: Call, meta: CallMeta) {
        if (meta.missedPosted || meta.answered || meta.rejected || !meta.ringingSeen) return
        val cause = try {
            call.details?.disconnectCause?.code
        } catch (_: Exception) {
            null
        }
        // Causes that mean the call was not missed (declined, answered elsewhere, local
        // hangup of a ringing call from another surface, blocked/busy/restricted).
        if (cause != null &&
            cause != DisconnectCause.MISSED &&
            cause != DisconnectCause.CANCELED &&
            cause != DisconnectCause.REMOTE &&
            cause != DisconnectCause.UNKNOWN &&
            cause != DisconnectCause.OTHER
        ) {
            if (cause == DisconnectCause.REJECTED) meta.rejected = true
            meta.missedPosted = true // handled, not a missed call
            return
        }
        meta.missedPosted = true
        NotificationController.onMissedCall(call)
    }

    fun addCall(call: Call) {
        synchronized(calls) { if (!calls.contains(call)) calls.add(call) }
        val meta = metaFor(call)
        val state = call.state
        if (state == Call.STATE_RINGING) meta.ringingSeen = true
        if (state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING) meta.answered = true
        postNotify()
    }

    fun onCallStateChanged(call: Call, state: Int) {
        val meta = metaFor(call)
        if (state == Call.STATE_RINGING) meta.ringingSeen = true
        if (state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING) meta.answered = true
        if (state == Call.STATE_DISCONNECTED) {
            maybePostMissed(call, meta)
            reportFailure(call, meta)
        }
        postNotify()
    }

    fun removeCall(call: Call) {
        val meta = metas[key(call)]
        if (meta != null) {
            maybePostMissed(call, meta)
            reportFailure(call, meta)
        }
        if (postDialWait?.first === call) postDialWait = null
        synchronized(calls) { calls.remove(call) }
        metas.remove(key(call))
        callStarts.remove(key(call))
        postNotify()
    }

    fun onUpdated() = postNotify()

    fun onAudioState(state: CallAudioState?) {
        audioState = state
        if (state != null) {
            speakerOn = (state.route and CallAudioState.ROUTE_SPEAKER) != 0
            mutedFlag = state.isMuted
            if (!speakerOn && state.route != 0) {
                lastNonSpeakerRoute = state.route
            }
        }
        postNotify()
    }

    fun onMuteChanged(muted: Boolean) {
        mutedFlag = muted
        postNotify()
    }

    fun getCalls(): List<Call> = synchronized(calls) { calls.toList() }

    /** Live calls, excluding calls that the user has already declined. */
    fun liveCalls(): List<Call> = getCalls().filter {
        it.state != Call.STATE_DISCONNECTED &&
            it.state != Call.STATE_DISCONNECTING &&
            !(metas[key(it)]?.rejected == true)
    }

    /** The call still waiting to be answered (not one the user is already answering/declining). */
    fun ringingCall(): Call? = getCalls().firstOrNull {
        it.state == Call.STATE_RINGING && !(metas[key(it)]?.answered == true) && !(metas[key(it)]?.rejected == true)
    }

    /**
     * The call that owns the in-call surface: pending ringing first, then dialing/active/holding.
     * Declined calls are skipped; a call being answered is still returned if nothing else is up.
     */
    fun primaryCall(): Call? {
        val list = getCalls().filter { metas[key(it)]?.rejected != true }
        if (list.isEmpty()) return null
        list.firstOrNull { it.state == Call.STATE_RINGING && !(metas[key(it)]?.answered == true) }?.let { return it }
        val order = intArrayOf(
            Call.STATE_SELECT_PHONE_ACCOUNT,
            Call.STATE_CONNECTING,
            Call.STATE_DIALING,
            Call.STATE_ACTIVE,
            Call.STATE_HOLDING,
            Call.STATE_DISCONNECTING,
        )
        for (s in order) list.firstOrNull { it.state == s }?.let { return it }
        list.firstOrNull { it.state == Call.STATE_RINGING }?.let { return it }
        return list.firstOrNull { it.state != Call.STATE_DISCONNECTED }
    }

    /** The established (non-ringing) call shown by the ongoing-call notification. */
    fun ongoingCall(): Call? {
        val list = liveCalls()
        val order = intArrayOf(
            Call.STATE_ACTIVE,
            Call.STATE_DIALING,
            Call.STATE_CONNECTING,
            Call.STATE_SELECT_PHONE_ACCOUNT,
            Call.STATE_HOLDING,
        )
        for (s in order) list.firstOrNull { it.state == s }?.let { return it }
        return list.firstOrNull { it.state == Call.STATE_RINGING && metas[key(it)]?.answered == true }
    }

    /** Any other live call besides [primary]. When a waiting call is ringing, prefer the active call. */
    fun otherLiveCall(primary: Call?): Call? {
        val list = liveCalls().filter { it !== primary }
        if (list.isEmpty()) return null
        return if (primary?.state == Call.STATE_RINGING) {
            list.firstOrNull { it.state == Call.STATE_ACTIVE }
                ?: list.firstOrNull { it.state == Call.STATE_HOLDING }
                ?: list.firstOrNull()
        } else {
            list.firstOrNull { it.state == Call.STATE_HOLDING }
                ?: list.firstOrNull { it.state == Call.STATE_ACTIVE }
                ?: list.firstOrNull()
        }
    }

    private fun updateTimer(primary: Call?) {
        val now = SystemClock.elapsedRealtime()
        for (c in getCalls()) {
            val k = key(c)
            when (c.state) {
                Call.STATE_ACTIVE -> if (!callStarts.containsKey(k)) callStarts[k] = now
                Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING -> callStarts.remove(k)
            }
        }
        activeSince = primary?.let { callStarts[key(it)] ?: 0L } ?: 0L
    }

    fun activeSinceFor(call: Call?): Long = call?.let { callStarts[key(it)] ?: 0L } ?: 0L

    /** Re-evaluates the call timer; safe to call from UI ticks. */
    fun ensureTimer() = updateTimer(primaryCall())

    fun isMuted(): Boolean = mutedFlag

    fun isHolding(): Boolean = primaryCall()?.state == Call.STATE_HOLDING

    /**
     * Answers the ringing call. If another call is active (call waiting), it is held
     * shortly afterwards in case the network/connection did not hold it itself.
     */
    fun answer() {
        val call = ringingCall() ?: return
        val meta = metaFor(call)
        meta.answered = true
        try {
            call.answer(VideoProfile.STATE_AUDIO_ONLY)
        } catch (_: Exception) {
            meta.answered = false
            postNotify()
            return
        }
        postNotify()
        main.postDelayed({
            val answered = getCalls().firstOrNull { it === call }
            if (answered != null && (answered.state == Call.STATE_ACTIVE || answered.state == Call.STATE_HOLDING)) {
                getCalls().filter { it !== call && it.state == Call.STATE_ACTIVE }.forEach {
                    try {
                        it.hold()
                    } catch (_: Exception) {
                    }
                }
            }
            postNotify()
        }, 600)
    }

    /** Rejects the ringing call (also handles call waiting without ending the active call). */
    fun reject() {
        val call = ringingCall() ?: return
        if (call.state != Call.STATE_RINGING) return
        val meta = metaFor(call)
        meta.rejected = true
        try {
            call.reject(false, null)
        } catch (_: Exception) {
            meta.rejected = false
        }
        postNotify()
    }

    /** Ends the established call (not a ringing waiting call). */
    fun hangup() {
        val target = ongoingCall() ?: primaryCall() ?: return
        if (target.state == Call.STATE_RINGING) {
            reject()
            return
        }
        try {
            target.disconnect()
        } catch (_: Exception) {
        }
        postNotify()
        // If ending the active call leaves exactly one held call (and nothing is ringing
        // or dialing), resume it automatically.
        main.postDelayed({
            val list = getCalls()
            val targetGone = list.firstOrNull { it === target } == null ||
                target.state == Call.STATE_DISCONNECTED || target.state == Call.STATE_DISCONNECTING
            val blocking = list.any {
                it.state == Call.STATE_ACTIVE || it.state == Call.STATE_DIALING || it.state == Call.STATE_RINGING ||
                    it.state == Call.STATE_CONNECTING || it.state == Call.STATE_SELECT_PHONE_ACCOUNT
            }
            val held = list.filter { it.state == Call.STATE_HOLDING }
            if (targetGone && !blocking && held.size == 1) {
                try {
                    held[0].unhold()
                } catch (_: Exception) {
                }
            }
            postNotify()
        }, 700)
    }

    /** The outgoing call waiting for the user to pick a SIM. */
    fun selectingCall(): Call? = liveCalls().firstOrNull { it.state == Call.STATE_SELECT_PHONE_ACCOUNT }

    fun setMuted(muted: Boolean) {
        if (service == null || (ongoingCall() == null && primaryCall() == null)) return
        try {
            service?.setMuted(muted)
        } catch (_: Exception) {
        }
        mutedFlag = muted
        postNotify()
    }

    /** While the AI is talking, only "Take over" may open the microphone. */
    fun toggleMute() {
        if (!CallAgent.holdsMic()) setMuted(!isMuted())
    }

    fun setSpeaker(on: Boolean) {
        if (ongoingCall() == null && primaryCall() == null) return
        val route = if (on) {
            CallAudioState.ROUTE_SPEAKER
        } else {
            // The previous device may have disconnected while on speaker.
            val supported = audioState?.supportedRouteMask ?: 0
            if (lastNonSpeakerRoute and supported != 0) lastNonSpeakerRoute else CallAudioState.ROUTE_WIRED_OR_EARPIECE
        }
        try {
            service?.setAudioRoute(route)
        } catch (_: Exception) {
        }
        speakerOn = on
        postNotify()
    }

    fun toggleSpeaker() = setSpeaker(!speakerOn)

    fun audioOptions(): List<AudioRoutes.Option> = AudioRoutes.options(service)

    fun selectAudio(option: AudioRoutes.Option) {
        try {
            option.select()
        } catch (_: Exception) {
            onAudioSwitchFailed()
        }
    }

    fun onAudioSwitchFailed() {
        service?.let { Toast.makeText(it.applicationContext, "Couldn't switch audio", Toast.LENGTH_SHORT).show() }
        postNotify()
    }

    fun toggleHold() {
        val call = ongoingCall() ?: primaryCall() ?: return
        if (call.state == Call.STATE_RINGING) return
        try {
            if (call.state == Call.STATE_HOLDING) call.unhold() else call.hold()
        } catch (_: Exception) {
        }
        postNotify()
    }

    /** Holds the active call and resumes the held one (call waiting). */
    fun swapCalls() {
        val current = ongoingCall() ?: primaryCall() ?: return
        if (current.state == Call.STATE_RINGING) return
        val held = getCalls().firstOrNull { it !== current && it.state == Call.STATE_HOLDING } ?: return
        val active = getCalls().firstOrNull { it !== held && it.state == Call.STATE_ACTIVE }
        if (active != null) {
            try {
                active.hold()
            } catch (_: Exception) {
            }
        }
        try {
            held.unhold()
        } catch (_: Exception) {
        }
        postNotify()
    }

    fun playDtmf(c: Char) {
        try {
            primaryCall()?.playDtmfTone(c)
        } catch (_: Exception) {
        }
    }

    fun stopDtmf() {
        try {
            primaryCall()?.stopDtmfTone()
        } catch (_: Exception) {
        }
    }
}
