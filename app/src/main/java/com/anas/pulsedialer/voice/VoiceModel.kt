package com.anas.pulsedialer.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Says 16 kHz speech in another voice (RVC), entirely on this phone: 32 kHz out, one [BLOCK] at a time.
 * [prepare] works out words and pitch, [speak] makes the sound; they may run on two threads.
 */
class VoiceModel(context: Context, dir: File, info: JSONObject) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val finder = PitchFinder()

    /** The new voice's usual pitch, and the usual pitch and its spread in semitones of who is being changed. */
    private val target = info.getDouble("pitch").toFloat()
    private val usual = info.getDouble("sourcePitch").toFloat()
    private val calm = minOf(1f, SPREAD / info.getDouble("sourceSpread").toFloat())

    /** Words: the first half on the AI chip, the rest on the CPU. */
    private val front: OrtSession
    private val back: OrtSession
    private val pre: OrtSession

    /** Sound, on the AI chip: [low] sees the whole block, [high] finishes it in pieces that fit the chip's fast memory. */
    private val low: OrtSession
    private val high: OrtSession

    private val input = FloatArray(WINDOW * 160)
    /** Results of [front] for the whole window; only the newest are worked out again. */
    private val heard = FloatArray((WINDOW * 160 - 80) / 320 * 512)
    private val silence: FloatArray
    private val raw = FloatArray(WINDOW)
    private val pitch = FloatArray(WINDOW)
    private val tail = FloatArray(FADE_SAMPLES)
    private var shift = 0
    private val random = Random()

    @Volatile var wordsMs = 0L; private set
    @Volatile var chipMs = 0L; private set

    init {
        // The AI chip reads this library from disk, not from inside the APK.
        val skel = File(dir, SKEL)
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            val entry = zip.getEntry("lib/arm64-v8a/$SKEL")
            if (skel.length() != entry.size) {
                zip.getInputStream(entry).use { i -> skel.outputStream().use { i.copyTo(it) } }
            }
        }
        Os.setenv("ADSP_LIBRARY_PATH", dir.path, true)
        val open = ArrayList<OrtSession>()
        fun load(name: String, options: OrtSession.SessionOptions) =
            env.createSession(File(dir, "$name.onnx").path, options).also { open += it }
        try {
            front = load("front", chip())
            back = load("back", cpu(3, spin = true))
            pre = load("pre", cpu(2))
            low = load("low", chip())
            high = load("high", chip())
            // The first runs are slow, and leave behind what silence looks like.
            repeat(WINDOW / BLOCK + 1) { speak(prepare(FloatArray(BLOCK * 160))) {} }
        } catch (e: Throwable) {
            open.forEach { it.close() }
            throw e
        }
        silence = heard.copyOf()
        tail.fill(0f)
    }

    /** The files are already prepared for this phone's chip. */
    private fun chip() = cpu(1).apply {
        addQnn(mapOf("backend_path" to "libQnnHtp.so", "htp_performance_mode" to "burst", "offload_graph_io_quantization" to "1"))
    }

    private fun cpu(threads: Int, spin: Boolean = false) = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        addConfigEntry("session.intra_op.allow_spinning", if (spin) "1" else "0")
    }

    private fun floats(a: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(a), shape)
    private inline fun <T> OrtSession.go(vararg inputs: Pair<String, OnnxTensor>, read: (OnnxTensor) -> T): T = try {
        run(mapOf(*inputs)).use { read(it.get(0) as OnnxTensor) }
    } finally {
        inputs.forEach { it.second.close() }
    }

    class Prepared(val phone: FloatArray, val f0: FloatArray, val first: Boolean)

    /** [block] is BLOCK * 160 samples at 16 kHz. [first] starts a new sentence from silence. */
    fun prepare(block: FloatArray, first: Boolean = false): Prepared = synchronized(input) {
        if (first) {
            input.fill(0f)
            raw.fill(0f)
            silence.copyInto(heard)
        }
        System.arraycopy(input, block.size, input, 0, input.size - block.size)
        block.copyInto(input, input.size - block.size)
        val t = now()
        val phone = words()
        findPitch()
        wordsMs = now() - t
        val f0 = FloatArray(WINDOW) {
            // Swings are reduced to the range the new voice was trained on.
            if (pitch[it] <= 0) 0f else (target * (pitch[it] / usual).pow(calm)).coerceIn(LOWEST, HIGHEST)
        }
        Prepared(phone, f0, first)
    }

    /** Hands the sound to [play] in pieces; BLOCK * [HOP] samples in total. */
    fun speak(p: Prepared, play: (FloatArray) -> Unit) = synchronized(tail) {
        if (p.first) tail.fill(0f)
        val t = now()
        val index = LongArray(WINDOW) { coarse(p.f0[it]) }
        val z = pre.go(
            "phone" to floats(p.phone, 1, WINDOW.toLong(), 768),
            "pitch" to OnnxTensor.createTensor(env, LongBuffer.wrap(index), longArrayOf(1, WINDOW.toLong())),
        ) { o -> FloatArray(192 * DECODED).also { o.floatBuffer.get(it) } }
        val sine = sine(p.f0.copyOfRange(START, START + DECODED))
        val coarse = low.go("z" to floats(z, 1, 192, DECODED.toLong()), "sine" to floats(sine, 1, sine.size.toLong(), 1)) { o ->
            FloatArray(DECODED * STEP * 256).also { o.floatBuffer.get(it) }
        }
        val y = FloatArray(DECODED * HOP)
        var played = 0
        var from = 0
        var ready = 0
        while (ready < DECODED * HOP) {
            // Neighbouring pieces overlap by at least a frame and meet in the middle: 5 ms at the edges are not exact.
            from = if (ready == 0) 0 else minOf(from + PIECE - 1, DECODED - PIECE)
            val part = high.go(
                "x" to floats(columns(coarse, from), 1, 256, PIECE * STEP.toLong()),
                "sine" to floats(sine.copyOfRange(from * HOP, (from + PIECE) * HOP), 1, (PIECE * HOP).toLong(), 1),
            ) { o -> FloatArray(PIECE * HOP).also { o.floatBuffer.get(it) } }
            val last = from + PIECE == DECODED
            val end = (from + PIECE) * HOP - if (last) 0 else HOP / 2
            part.copyInto(y, ready, ready - from * HOP, end - from * HOP)
            if (ready == 0) { played = align(y) }
            ready = end
            val until = if (last) shift + BLOCK * HOP else minOf(end, shift + BLOCK * HOP)
            if (until > played) play(y.copyOfRange(played, until))
            played = maxOf(played, until)
        }
        System.arraycopy(y, shift + BLOCK * HOP, tail, 0, FADE_SAMPLES)
        chipMs = now() - t
    }

    private fun columns(a: FloatArray, from: Int): FloatArray {
        val all = DECODED * STEP
        val n = PIECE * STEP
        return FloatArray(256 * n).also { for (c in 0 until 256) System.arraycopy(a, c * all + from * STEP, it, c * n, n) }
    }

    private fun words(): FloatArray {
        val newest = input.copyOfRange(input.size - HEARD * 160, input.size)
        val h = front.go("x" to floats(newest, 1, newest.size.toLong())) { t ->
            FloatArray(t.info.shape[1].toInt() * 512).also { t.floatBuffer.get(it) }
        }
        val fresh = BLOCK / 2 * 512
        System.arraycopy(heard, fresh, heard, 0, heard.size - fresh)
        h.copyInto(heard, heard.size - fresh, h.size - fresh)
        return back.go("h" to floats(heard, 1, heard.size / 512L, 512), read = ::spread)
    }

    private fun spread(t: OnnxTensor): FloatArray {
        val n = t.info.shape[1].toInt()
        val f = FloatArray(n * 768).also { t.floatBuffer.get(it) }
        // 20 ms features to 10 ms frames; the last one is repeated.
        return FloatArray(WINDOW * 768).also { out ->
            for (i in 0 until WINDOW) System.arraycopy(f, minOf(i / 2, n - 1) * 768, out, i * 768, 768)
        }
    }

    private fun findPitch() {
        System.arraycopy(raw, BLOCK, raw, 0, WINDOW - BLOCK)
        // Frames that were near the edge last time are looked at again.
        finder.find(input, raw, WINDOW - BLOCK - 4, WINDOW)
        raw.copyInto(pitch)
        fillGaps(pitch)
    }

    private fun fillGaps(f: FloatArray) {
        val known = f.indices.filter { f[it] > 0 }
        if (known.isEmpty()) return
        for (i in 0 until known.first()) f[i] = f[known.first()]
        for (i in known.last() + 1 until f.size) f[i] = f[known.last()]
        for ((a, b) in known.zipWithNext()) for (i in a + 1 until b) f[i] = f[a] + (f[b] - f[a]) * (i - a) / (b - a)
    }

    private fun coarse(f: Float): Long {
        val lo = 1127 * ln(1 + 50f / 700)
        val hi = 1127 * ln(1 + 1100f / 700)
        val mel = 1127 * ln(1 + f / 700)
        return if (mel <= 0) 1 else ((mel - lo) * 254 / (hi - lo) + 1).coerceIn(1f, 255f).roundToLong()
    }

    private fun sine(f0: FloatArray): FloatArray {
        val out = FloatArray(f0.size * HOP)
        var phase = 0.0
        for (i in f0.indices) {
            val step = f0[i] / RATE.toDouble()
            for (k in 0 until HOP) {
                val noise = random.nextGaussian().toFloat()
                out[i * HOP + k] = if (f0[i] > 0) 0.1f * sin(2 * PI * (phase + step * (k + 1))).toFloat() + 0.003f * noise else 0.1f / 3 * noise
            }
            phase = (phase + step * HOP) % 1.0
        }
        return out
    }

    /** SOLA: slides the new block to where it best matches the last one, then crossFADE_SAMPLESs. Returns where it starts. */
    private fun align(y: FloatArray): Int {
        var bestScore = Float.NEGATIVE_INFINITY
        for (o in 0 until HOP) {
            var dot = 0f
            var energy = 1e-8f
            var i = 0
            while (i < FADE_SAMPLES) {
                dot += y[o + i] * tail[i]
                energy += y[o + i] * y[o + i]
                i += 2
            }
            val score = dot / sqrt(energy)
            if (score > bestScore) { bestScore = score; shift = o }
        }
        for (i in 0 until FADE_SAMPLES) {
            val w = sin(0.5 * PI * i / FADE_SAMPLES).pow(2).toFloat()
            y[shift + i] = y[shift + i] * w + tail[i] * (1 - w)
        }
        return shift
    }

    private fun now() = System.nanoTime() / 1_000_000

    override fun close() = listOf(front, back, pre, low, high).forEach { it.close() }

    companion object {
        /** Lengths in frames of 10 ms: played at a time, listened to in total, and looked ahead. */
        const val BLOCK = 26
        private const val WINDOW = 160
        private const val LOOK = 8
        const val RATE = 32000
        const val HOP = RATE / 100
        /** The block, a 20 ms crossfade and 10 ms to line blocks up. */
        private const val DECODED = BLOCK + 3
        private const val START = WINDOW - LOOK - DECODED
        /** How far the sound runs behind what went in. */
        const val BEHIND_MS = (WINDOW - START - BLOCK) * 10
        private const val HEARD = 56
        private const val FADE_SAMPLES = 2 * HOP
        private const val PIECE = 6
        private const val STEP = 10
        private const val SPREAD = 2.3f
        private const val LOWEST = 105f
        private const val HIGHEST = 210f
        private const val SKEL = "libQnnHtpV73Skel.so"
    }
}
