package com.anas.pulsedialer.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.ByteArrayOutputStream

/** Plays a saved AI sentence in the installed voice on this phone's speaker, the same way a call would. */
object VoicePreview {
    @Volatile private var busy = false

    /** [done] gets null, or what went wrong. Runs on a background thread. */
    fun play(context: Context, done: (String?) -> Unit) {
        if (busy) return
        busy = true
        val app = context.applicationContext
        Thread {
            VoiceChanger.acquire(app)
            var problem: String? = null
            var track: AudioTrack? = null
            var stream: VoiceStream? = null
            try {
                val pcm = VoiceChanger.clip(app, "sample.pcm") ?: error("No sample sentence is installed")
                VoiceChanger.await(30_000) ?: error("The voice could not be loaded")
                val t = AudioTrack.Builder().setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                ).setAudioFormat(
                    AudioFormat.Builder().setSampleRate(24000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                ).setBufferSizeInBytes(48000 * 20).build().also { track = it }
                t.setStartThresholdInFrames(1)
                t.play()
                val out = ByteArrayOutputStream()
                val started = System.currentTimeMillis()
                var firstMs = 0L
                val s = VoiceStream(object : VoiceStream.Output {
                    override fun play(pcm24k: ByteArray) {
                        if (firstMs == 0L) firstMs = System.currentTimeMillis() - started
                        t.write(pcm24k, 0, pcm24k.size)
                        out.write(pcm24k)
                    }
                    override fun hasRunDry() = t.playbackHeadPosition >= out.size() / 2
                }).also { stream = it }
                // Sent the way the AI sends it: in small pieces, faster than it is spoken.
                for (i in pcm.indices step 4800) {
                    s.push(pcm.copyOfRange(i, minOf(i + 4800, pcm.size)))
                    Thread.sleep(40)
                }
                Thread.sleep(300)
                val end = System.currentTimeMillis() + 30_000
                while ((!s.isQuiet() || t.playbackHeadPosition < out.size() / 2) && System.currentTimeMillis() < end) Thread.sleep(50)
                val m = VoiceChanger.await(0)
                Log.i("PulseVoice", "preview: first sound after $firstMs ms, gaps ${s.gaps}, words ${m?.wordsMs} sound ${m?.chipMs} ms, gave up ${s.gaveUp}")
                app.cacheDir.resolve("preview.pcm").writeBytes(out.toByteArray())
                if (s.gaveUp) problem = "This phone was too busy, so part of it played in the normal voice"
            } catch (e: Exception) {
                problem = e.message
            }
            stream?.close()
            track?.release()
            VoiceChanger.release()
            busy = false
            done(problem)
        }.start()
    }
}
