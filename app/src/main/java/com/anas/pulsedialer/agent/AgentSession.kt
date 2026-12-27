package com.anas.pulsedialer.agent

import android.content.Context
import com.anas.pulsedialer.voice.VoiceChanger
import com.anas.pulsedialer.voice.VoiceStream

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

    private val changed = VoiceChanger.chosen(context)
    private val live = GeminiLive(key, prompt, opening, changed?.getString("source") ?: GeminiLive.VOICE, this)
    private var stream: VoiceStream? = null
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
        val out = voice
        if (changed != null && out != null) {
            VoiceChanger.acquire(context)
            stream = VoiceStream(object : VoiceStream.Output {
                override fun play(pcm24k: ByteArray) = out.play(pcm24k)
                override fun hasRunDry() = out.isQuiet()
            })
        }
        if (!CallCapture.add(context, this)) return fail("Can't hear the call")
        live.connect()
    }

    fun close() {
        if (over) return
        over = true
        live.close()
        // Waits for the step that is running, so not on the main thread.
        stream?.let { s ->
            Thread {
                s.close()
                VoiceChanger.release()
            }.start()
        }
        voice?.close()
        CallCapture.remove(this)
    }

    fun isQuiet(): Boolean = (stream?.isQuiet() ?: true) && (voice?.isQuiet() ?: true)

    private fun fail(reason: String) {
        if (over) return
        close()
        listener.onFailed(reason)
    }

    override fun onAudio(data: ShortArray, frames: Int) = live.send(down.process(data, frames))
    override fun onLost(reason: String) = fail(reason)
    override fun onReady() = listener.onReady()
    override fun onVoice(pcm24k: ByteArray) {
        stream?.push(pcm24k) ?: voice?.play(pcm24k)
    }
    override fun onInterrupted() {
        stream?.flush()
        voice?.flush()
    }
    override fun onCaption(fromAgent: Boolean, text: String) = listener.onCaption(fromAgent, text)
    override fun onEndCall() = listener.onEndCall()
    override fun onClosed(reason: String) = fail(reason)
}
