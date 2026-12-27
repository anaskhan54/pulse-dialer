package com.anas.pulsedialer.voice

import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Takes the AI's 24 kHz speech and hands it on in the installed voice, still 24 kHz. If this phone
 * can't keep up or something breaks, the rest of the call continues in the AI's own voice.
 */
class VoiceStream(private val output: Output) {
    interface Output {
        fun play(pcm24k: ByteArray)
        /** Everything played so far has been heard. */
        fun hasRunDry(): Boolean
    }

    private class Input(val pcm: ByteArray, val generation: Int)
    private class Job(val raw: ShortArray, val prepared: VoiceModel.Prepared?, val first: Boolean, val generation: Int)

    private val input = LinkedBlockingQueue<Input>()
    private val jobs = LinkedBlockingQueue<Job>(2)
    private val pending = AtomicInteger()

    @Volatile private var model: VoiceModel? = null
    @Volatile private var generation = 0
    @Volatile private var running = true
    var gaps = 0; private set

    /** The rest of this call uses the AI's own voice. */
    @Volatile var gaveUp = false; private set

    private val threads = listOf(Thread(::prepare, "PulseVoicePrepare"), Thread(::speak, "PulseVoiceSpeak")).onEach { it.start() }

    fun push(pcm24k: ByteArray) {
        pending.incrementAndGet()
        input.add(Input(pcm24k, generation))
    }

    /** The other person started talking: drop what has not been said yet. */
    fun flush() {
        generation++
    }

    fun isQuiet(): Boolean = pending.get() == 0

    /** Waits for the running step, so the voice is free for the next user. */
    fun close() {
        running = false
        threads.forEach { it.join(3000) }
    }

    private fun prepare() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        model = VoiceChanger.await(LOAD_MS)
        if (model == null) giveUp("not loaded")
        val to16k = Resampler(24000, 16000)
        val block = ShortArray(SAMPLES)
        var filled = 0
        var first = true
        var current = generation
        fun send() {
            block.fill(0, filled, SAMPLES)
            var p: VoiceModel.Prepared? = null
            if (!gaveUp) try {
                if (first) to16k.reset()
                p = model!!.prepare(to16k.process(FloatArray(SAMPLES) { block[it] / 32768f }), first)
            } catch (e: Exception) {
                giveUp("prepare failed: ${e.message}")
            }
            pending.incrementAndGet()
            val job = Job(block.copyOf(), p, first, current)
            while (running && !jobs.offer(job, 100, TimeUnit.MILLISECONDS)) Unit
            first = false
            filled = 0
        }
        while (running) {
            val next = input.poll(SENTENCE_END_MS, TimeUnit.MILLISECONDS)
            if (next == null) {
                // End of the sentence: push out the rest, plus the part the voice holds back.
                if (current == generation && (!first || filled > 0)) {
                    val spare = SAMPLES - filled
                    send()
                    if (spare < HELD_BACK && !gaveUp) send()
                }
                first = true
                filled = 0
                continue
            }
            if (next.generation != current) {
                current = next.generation
                first = true
                filled = 0
            }
            var i = 0
            while (i + 1 < next.pcm.size && running && next.generation == generation) {
                block[filled++] = ((next.pcm[i + 1].toInt() shl 8) or (next.pcm[i].toInt() and 0xff)).toShort()
                i += 2
                if (filled == SAMPLES) send()
            }
            pending.decrementAndGet()
        }
    }

    private fun speak() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val to24k = Resampler(VoiceModel.RATE, 24000)
        while (running) {
            val job = jobs.poll(100, TimeUnit.MILLISECONDS) ?: continue
            val p = job.prepared
            var played = false
            if (job.generation == generation && p != null && !gaveUp) try {
                if (job.first) to24k.reset()
                // What comes out before the first word is only silence.
                var skip = if (job.first) (VoiceModel.BEHIND_MS - 10) * VoiceModel.RATE / 1000 else 0
                model!!.speak(p) { y ->
                    val cut = minOf(skip, y.size)
                    skip -= cut
                    if (cut < y.size && job.generation == generation && running) {
                        if (!played && !job.first && output.hasRunDry()) gaps++
                        played = true
                        output.play(bytes(to24k.process(y.copyOfRange(cut, y.size))))
                    }
                }
                if (gaps >= MAX_GAPS) giveUp("too slow")
            } catch (e: Exception) {
                giveUp("speak failed: ${e.message}")
            }
            if (gaveUp && !played && job.generation == generation && running) output.play(bytes(job.raw))
            pending.decrementAndGet()
        }
    }

    private fun giveUp(why: String) {
        if (!gaveUp) Log.w("PulseVoice", "back to the AI's own voice: $why")
        gaveUp = true
    }

    companion object {
        private const val SAMPLES = VoiceModel.BLOCK * 240
        private const val HELD_BACK = VoiceModel.BEHIND_MS * 24
        private const val SENTENCE_END_MS = 250L
        private const val LOAD_MS = 5000L
        private const val MAX_GAPS = 4

        private fun bytes(y: FloatArray) = bytes(ShortArray(y.size) { (y[it].coerceIn(-1f, 1f) * 32767).toInt().toShort() })
        private fun bytes(s: ShortArray) = ByteArray(s.size * 2) { (s[it / 2].toInt() shr (8 * (it and 1))).toByte() }
    }
}
