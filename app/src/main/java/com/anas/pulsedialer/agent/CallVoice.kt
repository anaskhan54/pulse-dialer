package com.anas.pulsedialer.agent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Plays 24 kHz mono PCM into the live call, so the other person hears it. Uses the phone's
 * Telephony Tx output, which keeps working while the microphone is muted (MODIFY_PHONE_STATE).
 */
class CallVoice(context: Context, private val onFailed: (String) -> Unit) {
    private class Clip(val data: ByteArray, val generation: Int)

    private val track: AudioTrack
    private val queue = LinkedBlockingQueue<Clip>()

    @Volatile
    private var generation = 0

    @Volatile
    private var running = true

    /** When the audio already handed over will have finished playing. */
    @Volatile
    private var busyUntil = 0L

    init {
        val am = context.getSystemService(AudioManager::class.java)
        val line = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_TELEPHONY } ?: error("this phone has no call output")
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(min, CHUNK * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED || !track.setPreferredDevice(line)) {
            track.release()
            error("call output refused")
        }
        Thread(::loop, "PulseCallVoice").start()
    }

    fun play(pcm: ByteArray) {
        queue.add(Clip(pcm, generation))
    }

    /** Drops everything not yet heard, e.g. when the other person starts talking. */
    fun flush() {
        generation++
        queue.clear()
    }

    fun isQuiet(): Boolean = queue.isEmpty() && System.nanoTime() > busyUntil

    fun close() {
        running = false
        queue.clear()
    }

    private fun loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val silence = ByteArray(CHUNK)
        var failure: String? = null
        try {
            track.play()
            repeat(10) { track.write(silence, 0, CHUNK) }
            // Anywhere else and the agent would talk out of this phone's own speaker.
            val to = track.routedDevice?.type
            if (to != AudioDeviceInfo.TYPE_TELEPHONY) failure = "voice was not routed to the call ($to)"
            while (running && failure == null) {
                val clip = queue.poll(10, TimeUnit.MILLISECONDS)
                if (clip == null) {
                    // Silence keeps the stream open, so the next reply starts without a gap.
                    if (track.write(silence, 0, CHUNK) < 0) failure = "voice output lost"
                    continue
                }
                var at = 0
                while (running && at < clip.data.size && clip.generation == generation) {
                    busyUntil = System.nanoTime() + 200_000_000L
                    val n = track.write(clip.data, at, minOf(CHUNK, clip.data.size - at))
                    if (n < 0) {
                        failure = "voice output lost"
                        break
                    }
                    at += n
                }
                if (clip.generation != generation) {
                    track.pause()
                    track.flush()
                    track.play()
                    busyUntil = 0L
                }
            }
        } catch (e: Exception) {
            failure = e.message ?: "voice output failed"
        }
        try {
            track.pause()
            track.flush()
        } catch (_: Exception) {
        }
        track.release()
        if (failure != null && running) {
            Log.w("PulseCallVoice", failure)
            onFailed(failure)
        }
    }

    companion object {
        const val RATE = 24000
        private const val CHUNK = RATE / 50 * 2
    }
}
