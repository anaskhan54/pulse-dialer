package com.anas.pulsedialer.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.anas.pulsedialer.PulseApp
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Holds the voice installed in files/voice (never part of the app or the repository) and keeps it
 * loaded only while it is needed.
 */
object VoiceChanger {
    private const val TAG = "PulseVoice"
    private const val KEEP_MS = 60_000L
    private val FILES = listOf("front.onnx", "back.onnx", "pre.onnx", "low.onnx", "high.onnx", "voice.json")

    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor()
    private var users = 0
    private val unload = Runnable {
        loader.execute {
            synchronized(this) { if (users > 0) return@execute }
            model?.close()
            model = null
        }
    }

    @Volatile
    private var model: VoiceModel? = null

    @Volatile
    private var broken = false

    private fun dir(context: Context) = File(context.filesDir, "voice")

    /** voice.json of the installed voice, or null if there is none. */
    fun installed(context: Context): JSONObject? {
        val dir = dir(context)
        if (FILES.any { !File(dir, it).exists() }) return null
        return try {
            JSONObject(File(dir, "voice.json").readText())
        } catch (_: Exception) {
            null
        }
    }

    /** The installed voice if the AI should use it. */
    fun chosen(context: Context): JSONObject? =
        if (PulseApp.get(context).prefs.changedAiVoice) installed(context) else null

    /** A saved sentence that belongs to the voice, 24 kHz 16-bit. */
    fun clip(context: Context, name: String): ByteArray? =
        File(dir(context), name).takeIf { it.exists() }?.readBytes()

    /** Starts loading. Call [release] once for every [acquire]. */
    fun acquire(context: Context) {
        val app = context.applicationContext
        synchronized(this) { users++ }
        main.removeCallbacks(unload)
        loader.execute {
            if (model != null || broken) return@execute
            try {
                val t = System.currentTimeMillis()
                model = VoiceModel(app, dir(app), installed(app) ?: error("voice files are missing"))
                Log.i(TAG, "ready in ${System.currentTimeMillis() - t} ms")
            } catch (e: Throwable) {
                broken = true
                Log.e(TAG, "voice could not be loaded", e)
            }
        }
    }

    fun release() {
        synchronized(this) { users-- }
        main.removeCallbacks(unload)
        main.postDelayed(unload, KEEP_MS)
    }

    /** Waits for the voice to load; null if it can't be used. Not on the main thread. */
    fun await(timeoutMs: Long): VoiceModel? {
        val until = System.currentTimeMillis() + timeoutMs
        while (model == null && !broken && System.currentTimeMillis() < until) Thread.sleep(20)
        return model
    }
}
