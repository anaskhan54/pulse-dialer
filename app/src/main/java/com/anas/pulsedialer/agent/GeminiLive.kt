package com.anas.pulsedialer.agent

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** A speech-to-speech session with Gemini Live. Callbacks arrive on a network thread. */
class GeminiLive(
    private val key: String,
    private val prompt: String,
    private val opening: String,
    private val voice: String,
    private val listener: Listener,
) : WebSocketListener() {
    interface Listener {
        fun onReady()
        fun onVoice(pcm24k: ByteArray)
        fun onInterrupted()
        fun onCaption(fromAgent: Boolean, text: String)
        fun onEndCall()
        fun onClosed(reason: String)
    }

    @Volatile
    private var ready = false

    @Volatile
    private var closed = false
    private var socket: WebSocket? = null

    fun connect() {
        val request = Request.Builder().url(URL).header("x-goog-api-key", key).build()
        socket = client.newWebSocket(request, this)
    }

    /** 16 kHz mono 16-bit PCM of the other person. */
    fun send(pcm16k: ByteArray) {
        if (!ready || closed) return
        val audio = JSONObject().put("data", Base64.encodeToString(pcm16k, Base64.NO_WRAP))
            .put("mimeType", "audio/pcm;rate=16000")
        socket?.send(JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString())
    }

    fun close() {
        closed = true
        socket?.close(1000, null)
        if (!ready) socket?.cancel()
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        val voiceConfig = JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice))
        val endCall = JSONObject().put("name", "end_call")
            .put("description", "Hangs up the phone call. Use only after you have said goodbye.")
            .put("behavior", "NON_BLOCKING")
        val setup = JSONObject()
            .put("model", "models/$MODEL")
            .put(
                "generationConfig",
                JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                    .put("temperature", TEMPERATURE)
                    .put("speechConfig", JSONObject().put("voiceConfig", voiceConfig))
            )
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", JSONArray().put(endCall))))
            .put(
                "realtimeInputConfig",
                JSONObject().put(
                    "automaticActivityDetection",
                    JSONObject().put("silenceDurationMs", 400).put("prefixPaddingMs", 100)
                )
            )
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
        webSocket.send(JSONObject().put("setup", setup).toString())
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (closed) return
        val m = JSONObject(text)
        if (m.has("setupComplete")) {
            ready = true
            webSocket.send(JSONObject().put("realtimeInput", JSONObject().put("text", opening)).toString())
            listener.onReady()
        }
        m.optJSONObject("serverContent")?.let { s ->
            if (s.optBoolean("interrupted")) listener.onInterrupted()
            s.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
                ?.let { listener.onCaption(false, it) }
            s.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
                ?.let { listener.onCaption(true, it) }
            val parts = s.optJSONObject("modelTurn")?.optJSONArray("parts")
            for (i in 0 until (parts?.length() ?: 0)) {
                val data = parts?.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data").orEmpty()
                if (data.isNotEmpty()) listener.onVoice(Base64.decode(data, Base64.DEFAULT))
            }
        }
        val calls = m.optJSONObject("toolCall")?.optJSONArray("functionCalls")
        for (i in 0 until (calls?.length() ?: 0)) {
            if (calls?.optJSONObject(i)?.optString("name") == "end_call") listener.onEndCall()
        }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        report("AI ended the session ($code) $reason")
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
        report(response?.let { "AI refused the connection (${it.code})" } ?: "No connection to the AI")

    private fun report(reason: String) {
        if (closed) return
        closed = true
        listener.onClosed(reason)
    }

    companion object {
        const val VOICE = "Zephyr"
        private const val MODEL = "gemini-live-1"

        /** Below the default, so the agent keeps to how the prompt says to address people. */
        private const val TEMPERATURE = 0.5
        private const val URL = "https://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).pingInterval(5, TimeUnit.SECONDS).build()
        }
    }
}
