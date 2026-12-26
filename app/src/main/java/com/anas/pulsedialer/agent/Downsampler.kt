package com.anas.pulsedialer.agent

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Takes one [channel] of the 48 kHz stereo capture (0 this side, 1 the other person) down to [rate]. */
class Downsampler(rate: Int, private val channel: Int) {
    private val step = CallCapture.RATE / rate
    private val taps = FloatArray(TAPS).also { h ->
        val mid = (TAPS - 1) / 2.0
        var sum = 0.0
        val raw = DoubleArray(TAPS) { i ->
            val x = i - mid
            val fc = 0.45 / step
            val sinc = if (x == 0.0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
            (sinc * (0.54 - 0.46 * cos(2 * PI * i / (TAPS - 1)))).also { sum += it }
        }
        for (i in h.indices) h[i] = (raw[i] / sum).toFloat()
    }
    private val history = FloatArray(TAPS)
    private var pos = 0
    private var phase = 0

    /** Little-endian 16-bit PCM. */
    fun process(stereo: ShortArray, frames: Int): ByteArray {
        val out = ByteArray(((phase + frames) / step) * 2)
        var o = 0
        for (i in 0 until frames) {
            history[pos] = stereo[i * 2 + channel].toFloat()
            pos = (pos + 1) % TAPS
            if (++phase < step) continue
            phase = 0
            var acc = 0f
            for (t in 0 until TAPS) acc += taps[t] * history[(pos + t) % TAPS]
            val v = acc.toInt().coerceIn(-32768, 32767)
            out[o++] = v.toByte()
            out[o++] = (v shr 8).toByte()
        }
        return out
    }

    private companion object {
        const val TAPS = 71
    }
}
