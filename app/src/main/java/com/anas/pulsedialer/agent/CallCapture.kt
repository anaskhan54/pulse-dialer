package com.anas.pulsedialer.agent

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log

/**
 * The one capture of the live call, shared by the recorder and the AI agent. Android gives
 * silence to all but one of several simultaneous call captures, so they must not open their own.
 * Frames are interleaved stereo: left is this side of the call, right is the other person.
 */
object CallCapture {
    const val RATE = 48000
    private const val FRAME = RATE / 50
    private const val TAG = "PulseCapture"

    interface Sink {
        /** [data] holds [frames] stereo frames and is only valid during the call. */
        fun onAudio(data: ShortArray, frames: Int)
        fun onLost(reason: String)
    }

    private val lock = Any()
    private var sinks: List<Sink> = emptyList()
    private var worker: Worker? = null

    /** Starts delivering to [sink]; false if the call audio cannot be captured. */
    fun add(context: Context, sink: Sink): Boolean = synchronized(lock) {
        if (worker == null) worker = open(context)?.also { it.start() } ?: return false
        sinks = sinks + sink
        true
    }

    fun remove(sink: Sink) {
        val done = synchronized(lock) {
            if (sink !in sinks) return
            sinks = sinks - sink
            if (sinks.isNotEmpty()) return
            worker.also { worker = null }
        }
        done?.quit()
    }

    @SuppressLint("MissingPermission")
    private fun open(context: Context): Worker? {
        var rec: AudioRecord? = null
        try {
            val builder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_CALL)
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                )
                .setBufferSizeInBytes(RATE * 4 / 2)
            if (Build.VERSION.SDK_INT >= 31) builder.setContext(context)
            rec = builder.build()
            rec.startRecording()
            if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) return Worker(rec)
            Log.w(TAG, "capture did not start")
        } catch (e: Exception) {
            Log.w(TAG, "capture unavailable: ${e.message}")
        }
        rec?.release()
        return null
    }

    private class Worker(private val rec: AudioRecord) : Thread("PulseCapture") {
        @Volatile
        private var running = true

        override fun run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ShortArray(FRAME * 2)
            var error = 0
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) {
                    error = n
                    break
                }
                if (n > 0) synchronized(lock) { sinks }.forEach { it.onAudio(buf, n / 2) }
            }
            try {
                rec.stop()
            } catch (_: Exception) {
            }
            rec.release()
            if (running) {
                val lost = synchronized(lock) {
                    if (worker === this) worker = null
                    sinks.also { sinks = emptyList() }
                }
                lost.forEach { it.onLost("audio input lost ($error)") }
            }
        }

        fun quit() {
            running = false
            if (currentThread() !== this) join(500)
        }
    }
}
