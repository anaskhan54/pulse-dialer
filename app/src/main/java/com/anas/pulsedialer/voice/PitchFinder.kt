package com.anas.pulsedialer.voice

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/** YIN pitch detection at 16 kHz, one value per 10 ms, 70 to 500 Hz; 0 when unvoiced. */
class PitchFinder {
    private val d = FloatArray(HI + 2)
    private val q = FloatArray(HI + 2)
    private val f = FloatArray(W + HI + 2)

    fun find(x: FloatArray, out: FloatArray, from: Int, to: Int) {
        var prev = if (from > 0 && out[from - 1] > 0) 16000 / out[from - 1] else 0f
        for (i in from until to) {
            // The window is centred on the frame; the newest frames reuse the last full window.
            val start = minOf(i * 160 - HALF, x.size - f.size)
            for (k in f.indices) f[k] = if (start + k in x.indices) x[start + k] else 0f
            val lag = lag(prev)
            out[i] = if (lag > 0) 16000 / lag else 0f
            prev = lag
        }
    }

    private fun lag(prev: Float): Float {
        var e0 = 0f
        for (k in 0 until W) e0 += f[k] * f[k]
        if (e0 / W < 1e-7f) return 0f
        var et = e0
        var sum = 0f
        q[0] = 1f
        for (t in 1..HI + 1) {
            et += f[t + W - 1] * f[t + W - 1] - f[t - 1] * f[t - 1]
            var ac = 0f
            for (k in 0 until W) ac += f[k] * f[k + t]
            d[t] = max(0f, e0 + et - 2 * ac)
            sum += d[t]
            q[t] = d[t] * t / max(sum, 1e-12f)
        }
        var best = 0
        for (t in LO until HI) if (isMin(t) && (best == 0 || q[t] < q[best])) best = t
        if (best == 0) return 0f
        var pick = best
        for (t in LO until HI) if (isMin(t) && q[t] < max(0.12f, q[best] + 0.05f)) { pick = t; break }
        if (prev > 0) {
            // Stay near the last pitch when it is almost as good: avoids octave jumps.
            var near = best
            for (t in LO until HI) if (isMin(t) && abs(ln(t / prev)) < abs(ln(near / prev))) near = t
            if (abs(ln(near / prev)) < 0.18f && q[near] < q[best] + 0.12f) pick = near
        }
        val a = q[pick - 1]
        val c = q[pick + 1]
        val den = a - 2 * q[pick] + c
        return pick + if (den > 1e-9f) 0.5f * (a - c) / den else 0f
    }

    private fun isMin(t: Int) = q[t] < LIMIT && q[t] <= q[t - 1] && q[t] < q[t + 1]

    private companion object {
        const val LO = 32
        const val HI = 230
        const val W = 640
        const val HALF = (W + HI) / 2
        const val LIMIT = 0.5f
    }
}
