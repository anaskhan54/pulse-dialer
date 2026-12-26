package com.anas.pulsedialer.agent

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Remembers the last few minutes of a call so the AI can be told what was said. The audio stays
 * in memory on this phone and is dropped with the call; it is only sent, for transcription,
 * when the user hands the call to the AI.
 */
class CallMemory(private val context: Context) : CallCapture.Sink {
    private class Side(channel: Int) {
        private val down = Downsampler(RATE, channel)
        private val ring = ByteArray(RATE * 2 * KEEP_S)
        private var total = 0L

        fun add(data: ShortArray, frames: Int) {
            val b = down.process(data, frames)
            val at = (total % ring.size).toInt()
            val first = minOf(b.size, ring.size - at)
            System.arraycopy(b, 0, ring, at, first)
            System.arraycopy(b, first, ring, 0, b.size - first)
            total += b.size
        }

        fun wav(): ByteArray {
            val n = minOf(total, ring.size.toLong()).toInt()
            val start = if (total > ring.size) (total % ring.size).toInt() else 0
            val out = ByteBuffer.allocate(44 + n).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(n)
            val first = minOf(n, ring.size - start)
            out.put(ring, start, first).put(ring, 0, n - first)
            return out.array()
        }
    }

    private val mine = Side(channel = 0)
    private val theirs = Side(channel = 1)
    private var frames = 0L

    @Volatile
    var running = false
        private set

    fun start(): Boolean {
        running = CallCapture.add(context, this)
        return running
    }

    fun stop() {
        running = false
        CallCapture.remove(this)
    }

    override fun onAudio(data: ShortArray, frames: Int) = synchronized(this) {
        mine.add(data, frames)
        theirs.add(data, frames)
        this.frames += frames
    }

    override fun onLost(reason: String) {
        running = false
    }

    /** What was said, one line per turn, or null if it could not be worked out. Blocking. */
    fun transcribe(key: String): String? {
        val (a, b) = synchronized(this) {
            if (frames < CallCapture.RATE * 2) return null
            mine.wav() to theirs.wav()
        }
        fun audio(wav: ByteArray) = JSONObject().put(
            "inlineData",
            JSONObject().put("mimeType", "audio/wav").put("data", Base64.encodeToString(wav, Base64.NO_WRAP))
        )
        return Gemini.ask(
            key,
            JSONArray()
                .put(JSONObject().put("text", "Track 1, Anas:")).put(audio(a))
                .put(JSONObject().put("text", "Track 2, the other person:")).put(audio(b))
                .put(JSONObject().put("text", ASK)),
            timeoutMs = 12_000,
        )?.takeUnless { it.contains("NOTHING SAID") }
    }

    private companion object {
        const val RATE = 8000
        const val KEEP_S = 300
        const val ASK = "These are the two sides of one phone call, recorded at the same time, so both tracks " +
            "share one clock. Write the conversation in the order it was spoken, one line per turn, each " +
            "starting with \"Anas: \" or \"Other person: \". No timestamps. Keep the words and language as spoken. " +
            "Replace any OTP, PIN, password, or card or bank number with [hidden]. Never invent words; " +
            "if a track is silent, write nothing for it. If nobody speaks at all, reply only NOTHING SAID."
    }
}

/** One plain (not live) question to Gemini. Blocking. */
object Gemini {
    private const val ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent"

    fun ask(key: String, parts: JSONArray, timeoutMs: Int): String? = try {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0))
            .toString().toByteArray()
        val c = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6000
            c.readTimeout = timeoutMs
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(body.size)
            c.setRequestProperty("content-type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body) }
            val reply = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val out = reply.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            (0 until out.length()).joinToString("") { out.getJSONObject(it).optString("text") }.trim().takeIf { it.isNotEmpty() }
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        android.util.Log.w("PulseGemini", "request failed: ${e.message}")
        null
    }
}
