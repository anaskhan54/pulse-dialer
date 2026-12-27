package com.anas.pulsedialer.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.Call
import android.widget.Toast
import com.anas.pulsedialer.BuildConfig
import com.anas.pulsedialer.ContactStore
import com.anas.pulsedialer.PulseApp
import com.anas.pulsedialer.R
import com.anas.pulsedialer.call.CallManager
import com.anas.pulsedialer.voice.VoiceChanger

/**
 * Lets the AI talk on a live call and gives the call back to the user. While the AI is on, the
 * microphone is muted, and it stays muted if the AI fails: the user may not be at the phone, so
 * only "Take over" opens it again. Main thread only.
 */
object CallAgent {
    enum class State { OFF, CONNECTING, ON, LOST }

    /** What the user wants done on a call that is about to be placed. */
    private class Task(val number: String, val text: String, val expires: Long)

    private const val CHANNEL = "ai_calls"
    private const val LOST_GRACE_MS = 15_000L
    private const val SILENT_CALL_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var session: AgentSession? = null
    private var call: Call? = null
    private var pendingAnswer: Call? = null
    private var task: Task? = null
    private var memory: CallMemory? = null
    private var memoryCall: Call? = null
    private var unattended = false
    private var attempts = 0
    private var lastSpeech = 0L
    private var farewell: CallVoice? = null
    private val transcript = StringBuilder()
    private var lastFromAgent: Boolean? = null
    private var firstMode = AgentPrompt.Mode.ANSWER
    private val instructions = ArrayList<String>()

    var state = State.OFF
        private set

    /** The AI will start as soon as the call connects. */
    fun isWaiting(): Boolean = pendingAnswer != null
    var caption = ""
        private set

    /** The conversation so far is being read before the AI joins. */
    var isCatchingUp = false
        private set
    var captionFromAgent = false
        private set

    fun init(context: Context) {
        app = context.applicationContext
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "AI call summaries", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    fun isAvailable(): Boolean {
        val ctx = app ?: return false
        return BuildConfig.GEMINI_KEY.isNotEmpty() &&
            listOf(
                Manifest.permission.MODIFY_PHONE_STATE,
                Manifest.permission.CAPTURE_AUDIO_OUTPUT,
                Manifest.permission.RECORD_AUDIO,
            ).all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    /** The AI owns the conversation, so the microphone must stay muted. */
    fun holdsMic(): Boolean = pendingAnswer != null || state == State.LOST || state == State.ON ||
        (state == State.CONNECTING && unattended)

    fun answerWithAi() {
        if (!isAvailable()) return
        pendingAnswer = CallManager.ringingCall() ?: return
        CallManager.answer()
    }

    fun handOver(note: String = "") {
        val active = CallManager.liveCalls().firstOrNull { it.state == Call.STATE_ACTIVE } ?: return
        if (isAvailable() && state == State.OFF) begin(active, AgentPrompt.Mode.HANDOVER, note)
    }

    /** The AI will speak on the next outgoing call to [number] and do what [text] says. */
    fun prepareTask(number: String, text: String) {
        task = Task(number, text, SystemClock.elapsedRealtime() + 60_000)
    }

    fun cancelTask() {
        task = null
    }

    /** Stops the AI at once and opens the microphone. */
    fun takeOver() {
        pendingAnswer = null
        task = null
        stopSession()
        CallManager.setMuted(false)
        changed()
    }

    /** Called on every call state change. */
    fun update() {
        pendingAnswer?.let { p ->
            if (p !in CallManager.getCalls() || p.state == Call.STATE_DISCONNECTED) {
                pendingAnswer = null
                task = null
            } else if (p.state == Call.STATE_ACTIVE) {
                pendingAnswer = null
                val t = task
                task = null
                if (p.details?.callDirection == Call.Details.DIRECTION_OUTGOING) {
                    begin(p, AgentPrompt.Mode.TASK, t?.text.orEmpty())
                } else {
                    begin(p, AgentPrompt.Mode.ANSWER, "")
                }
            }
        }
        matchTask()
        updateMemory()
        val c = call ?: return
        if (c !in CallManager.getCalls() || c.state == Call.STATE_DISCONNECTED) {
            finish()
        } else if (c.state == Call.STATE_HOLDING && state != State.OFF) {
            takeOver()
        }
    }

    /** Ties the prepared task to its outgoing call while it is still being connected. */
    private fun matchTask() {
        val t = task ?: return
        if (pendingAnswer != null) return
        if (SystemClock.elapsedRealtime() > t.expires) {
            task = null
            return
        }
        pendingAnswer = CallManager.liveCalls().firstOrNull {
            (it.state == Call.STATE_CONNECTING || it.state == Call.STATE_DIALING) &&
                it.details?.callDirection == Call.Details.DIRECTION_OUTGOING &&
                ContactStore.normalizeNumber(it.details?.handle?.schemeSpecificPart.orEmpty()) ==
                ContactStore.normalizeNumber(t.number)
        } ?: return
        CallManager.setMuted(true)
    }

    /** Remembers what the user and the other person say, while the AI is not the one talking. */
    private fun updateMemory() {
        val active = CallManager.liveCalls().firstOrNull { it.state == Call.STATE_ACTIVE }
        val wanted = active.takeIf { state == State.OFF && pendingAnswer == null && isAvailable() }
        if (state != State.OFF) return // begin() owns the memory during a handover
        if (wanted === memoryCall) return
        if (wanted == null && memoryCall?.state == Call.STATE_HOLDING) return
        memory?.stop()
        memory = null
        memoryCall = wanted
        if (wanted != null) memory = CallMemory(app ?: return).takeIf { it.start() }
    }

    private fun begin(target: Call, mode: AgentPrompt.Mode, note: String) {
        val ctx = app ?: return
        if (call !== target) {
            resetTranscript()
            firstMode = mode
        }
        if (note.isNotBlank()) instructions.add(note)
        val earlier = memory.takeIf { memoryCall === target }
        if (memory !== earlier) memory?.stop()
        memory = null
        memoryCall = null
        call = target
        unattended = mode != AgentPrompt.Mode.HANDOVER
        lastSpeech = SystemClock.elapsedRealtime()
        caption = ""
        state = State.CONNECTING
        // On a handover the user keeps talking until the AI is ready.
        if (unattended) CallManager.setMuted(true)
        main.postDelayed(silenceCheck, SILENT_CALL_MS)
        val attempt = ++attempts
        isCatchingUp = earlier != null
        if (earlier == null) {
            connect(ctx, mode, note)
        } else {
            // The user keeps talking, and is still being remembered, while this runs.
            Thread {
                val said = earlier.transcribe(BuildConfig.GEMINI_KEY)
                earlier.stop()
                main.post {
                    if (attempt != attempts || state != State.CONNECTING) return@post
                    if (said != null) {
                        transcript.append('\n').append(said)
                        lastFromAgent = null
                    }
                    connect(ctx, mode, note)
                    if (said == null) {
                        Toast.makeText(ctx, "AI joined without the earlier conversation", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
        changed()
    }

    private fun connect(ctx: Context, mode: AgentPrompt.Mode, note: String) {
        lateinit var s: AgentSession
        val prompt = AgentPrompt.load(ctx, male = VoiceChanger.chosen(ctx)?.optBoolean("male") ?: false)
        fun onMain(block: () -> Unit) = main.post { if (session === s) block() }
        s = AgentSession(
            ctx, BuildConfig.GEMINI_KEY, prompt.build(mode, note, transcript.toString().trim()), prompt.opening,
            object : AgentSession.Listener {
                override fun onReady() {
                    onMain {
                        state = State.ON
                        CallManager.setMuted(true)
                        changed()
                    }
                }
                override fun onCaption(fromAgent: Boolean, text: String) {
                    onMain { addCaption(fromAgent, text) }
                }
                override fun onEndCall() {
                    onMain { hangUpWhenQuiet(s, SystemClock.elapsedRealtime() + 12_000, 0) }
                }
                override fun onFailed(reason: String) {
                    onMain { onSessionFailed(reason) }
                }
            },
        )
        session = s
        s.start()
    }

    private fun addCaption(fromAgent: Boolean, text: String) {
        lastSpeech = SystemClock.elapsedRealtime()
        if (lastFromAgent != fromAgent) {
            transcript.append(if (fromAgent) "\nAI: " else "\nOther person: ")
            caption = ""
        }
        lastFromAgent = fromAgent
        captionFromAgent = fromAgent
        transcript.append(text)
        caption = (caption + text).trimStart().let { if (it.length <= 150) it else "…" + it.takeLast(150).substringAfter(' ') }
        changed()
    }

    /** Lets the goodbye finish playing before the call is ended. */
    private fun hangUpWhenQuiet(s: AgentSession, deadline: Long, quietChecks: Int) {
        val quiet = if (s.isQuiet()) quietChecks + 1 else 0
        if (quiet >= 6 || SystemClock.elapsedRealtime() > deadline) {
            call?.disconnect()
        } else {
            main.postDelayed({ if (session === s) hangUpWhenQuiet(s, deadline, quiet) }, 200)
        }
    }

    private val silenceCheck = object : Runnable {
        override fun run() {
            if (!unattended || state == State.OFF) return
            val left = lastSpeech + SILENT_CALL_MS - SystemClock.elapsedRealtime()
            if (left <= 0) call?.disconnect() else main.postDelayed(this, left)
        }
    }

    private fun onSessionFailed(reason: String) {
        val ctx = app ?: return
        val wasTalking = state == State.ON || unattended
        session = null
        if (!wasTalking) {
            // The user is still talking and was never muted.
            state = State.OFF
            Toast.makeText(ctx, "AI couldn't join: $reason", Toast.LENGTH_LONG).show()
        } else {
            state = State.LOST
            caption = reason
            captionFromAgent = false
            ctx.getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 400), -1))
            main.postDelayed(sayGoodbye, LOST_GRACE_MS)
        }
        changed()
    }

    /** Nobody took over after the AI dropped out: play a saved message and end the call. */
    private val sayGoodbye = Runnable {
        val ctx = app
        if (state != State.LOST || ctx == null) return@Runnable
        try {
            val v = CallVoice(ctx) { main.post { if (state == State.LOST) call?.disconnect() } }
            farewell = v
            val pcm = VoiceChanger.chosen(ctx)?.let { VoiceChanger.clip(ctx, "farewell.pcm") } ?: ctx.resources.openRawResource(R.raw.agent_farewell).use { it.readBytes() }
            v.play(pcm)
            main.postDelayed({ if (farewell === v) call?.disconnect() }, pcm.size / 48L + 700)
        } catch (_: Exception) {
            call?.disconnect()
        }
    }

    private fun stopSession() {
        attempts++
        main.removeCallbacks(sayGoodbye)
        main.removeCallbacks(silenceCheck)
        session?.close()
        session = null
        farewell?.close()
        farewell = null
        state = State.OFF
        caption = ""
    }

    private fun finish() {
        val ended = call
        stopSession()
        call = null
        val text = transcript.toString().trim()
        resetTranscript()
        val ctx = app
        if (ctx != null && ended != null && text.contains("Other person: ")) {
            val now = System.currentTimeMillis()
            val start = ended.details?.connectTimeMillis?.takeIf { it > 0 } ?: now
            val number = ended.details?.handle?.schemeSpecificPart.orEmpty()
            val record = AiCall(now, number, start, now, firstMode, instructions.joinToString("\n"), text, summary = null)
            Thread {
                AiCallStore.save(ctx, record)
                AiCallStore.summarise(ctx, BuildConfig.GEMINI_KEY, record.id)
                AiCallStore.get(ctx, record.id)?.let { notifyDone(ctx, it) }
            }.start()
        }
        changed()
    }

    private fun resetTranscript() {
        transcript.setLength(0)
        lastFromAgent = null
        instructions.clear()
    }

    private fun notifyDone(ctx: Context, c: AiCall) {
        val who = PulseApp.get(ctx).contacts.lookupName(c.number) ?: c.number.ifBlank { "Unknown" }
        val text = c.summary ?: "Tap to see the conversation"
        val open = PendingIntent.getActivity(
            ctx, 0, AiCallActivity.intent(ctx, c.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai)
            .setContentTitle("AI call · $who")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java)
                .notify("ai_summary", (c.id / 1000).toInt(), n)
        } catch (_: Exception) {
        }
    }

    private fun changed() = CallManager.onUpdated()
}
