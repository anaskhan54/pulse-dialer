package com.anas.pulsedialer.agent

import android.content.Context

/** Connects the live call to the AI: the caller's voice goes up, the AI's voice goes into the call. */
class AgentSession(
    private val context: Context,
    key: String,
    prompt: String,
    opening: String,
    private val listener: Listener,
) : CallCapture.Sink, GeminiLive.Listener {
    interface Listener {
        fun onReady()
        fun onCaption(fromAgent: Boolean, text: String)
        /** The AI has said goodbye and wants the call ended. */
        fun onEndCall()
        fun onFailed(reason: String)
    }

    private val live = GeminiLive(key, prompt, opening, this)
    private val down = Downsampler(16000, channel = 1)
    private var voice: CallVoice? = null

    @Volatile
    private var over = false

    fun start() {
        try {
            voice = CallVoice(context) { fail(it) }
        } catch (e: Exception) {
            return fail(e.message ?: "call output unavailable")
        }
        if (!CallCapture.add(context, this)) return fail("Can't hear the call")
        live.connect()
    }

    fun close() {
        over = true
        live.close()
        voice?.close()
        CallCapture.remove(this)
    }

    fun isQuiet(): Boolean = voice?.isQuiet() ?: true

    private fun fail(reason: String) {
        if (over) return
        close()
        listener.onFailed(reason)
    }

    override fun onAudio(data: ShortArray, frames: Int) = live.send(down.process(data, frames))
    override fun onLost(reason: String) = fail(reason)
    override fun onReady() = listener.onReady()
    override fun onVoice(pcm24k: ByteArray) {
        voice?.play(pcm24k)
    }
    override fun onInterrupted() {
        voice?.flush()
    }
    override fun onCaption(fromAgent: Boolean, text: String) = listener.onCaption(fromAgent, text)
    override fun onEndCall() = listener.onEndCall()
    override fun onClosed(reason: String) = fail(reason)
}
