package com.anas.pulsedialer.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Changes the sample rate of a stream, filtering out what the lower rate can't hold. */
class Resampler(from: Int, to: Int) {
    private val divisor = gcd(from, to)
    private val up = to / divisor
    private val down = from / divisor
    private val taps = DoubleArray(up * SPAN).also { h ->
        val cut = 0.46 * minOf(1.0, to.toDouble() / from) / up
        val mid = (h.size - 1) / 2.0
        for (i in h.indices) {
            val x = i - mid
            val sinc = if (x == 0.0) 2 * cut else sin(2 * PI * cut * x) / (PI * x)
            h[i] = sinc * (0.54 - 0.46 * cos(2 * PI * i / (h.size - 1)))
        }
        val sum = h.sum() / up
        for (i in h.indices) h[i] /= sum
    }
    private var past = FloatArray(SPAN - 1)
    /** Position of the next output, in 1/[up] input samples from the start of the next [process]. */
    private var at = 0

    fun reset() {
        past.fill(0f)
        at = 0
    }

    fun process(x: FloatArray): FloatArray {
        val all = past + x
        val out = FloatArray(maxOf(0, (x.size * up - at + down - 1) / down))
        for (o in out.indices) {
            val i = at / up + SPAN - 1
            var k = at % up
            var sum = 0.0
            for (j in 0 until SPAN) {
                sum += taps[k] * all[i - j]
                k += up
            }
            out[o] = sum.toFloat()
            at += down
        }
        at -= x.size * up
        past = all.copyOfRange(all.size - (SPAN - 1), all.size)
        return out
    }

    private companion object {
        const val SPAN = 32
        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    }
}
