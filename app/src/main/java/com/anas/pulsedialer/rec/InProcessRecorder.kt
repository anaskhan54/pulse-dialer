package com.anas.pulsedialer.rec

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.anas.pulsedialer.agent.CallCapture
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * In-process call recorder. Records from [CallCapture], which it shares with the AI agent, and
 * only if that is unavailable opens its own AudioRecord with MediaRecorder.AudioSource.VOICE_CALL
 * (falling back to VOICE_COMMUNICATION / MIC), which captures both sides of a call.
 *
 * VOICE_CALL capture requires CAPTURE_AUDIO_OUTPUT, a privileged permission granted
 * to Pulse because it is installed in /system/priv-app with a privapp-permissions
 * allowlist. No root daemon or socket is involved.
 */
class InProcessRecorder(
    private val context: Context,
    private val output: File,
    private val requestedRate: Int = 44100,
    private val onEndedEarly: (String) -> Unit = {},
) {
    @Volatile
    var error: String? = null
        private set

    @Volatile
    var sourceUsed: Int = 0
        private set

    @Volatile
    var rateUsed: Int = 0
        private set

    @Volatile
    private var stopRequested = false

    @Volatile
    private var recorder: AudioRecord? = null

    private var thread: Thread? = null

    fun start(): Boolean {
        try {
            output.parentFile?.mkdirs()
        } catch (_: Exception) {
        }
        if (startShared()) return true
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_CALL,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )
        val rates = intArrayOf(requestedRate, 44100, 16000, 8000).distinct()
        var lastError = "no audio source available"

        for (source in sources) {
            for (rate in rates) {
                val minBuf = try {
                    AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                } catch (_: Exception) {
                    -1
                }
                if (minBuf <= 0) continue
                val bufSize = maxOf(minBuf * 2, rate)

                var rec: AudioRecord? = null
                try {
                    val format = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                    rec = AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(bufSize)
                        .build()
                } catch (e: Exception) {
                    lastError = "build src=$source rate=$rate: ${e.message}"
                    Log.w(TAG, lastError)
                }
                if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                    try {
                        rec?.release()
                    } catch (_: Exception) {
                    }
                    continue
                }
                try {
                    rec.startRecording()
                } catch (e: Exception) {
                    lastError = "start src=$source rate=$rate: ${e.message}"
                    Log.w(TAG, lastError)
                    try {
                        rec.release()
                    } catch (_: Exception) {
                    }
                    continue
                }
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    lastError = "not recording src=$source rate=$rate"
                    try {
                        rec.release()
                    } catch (_: Exception) {
                    }
                    continue
                }

                val raf = try {
                    RandomAccessFile(output, "rw").also {
                        it.setLength(0)
                        writeWavHeader(it, rate, 0)
                    }
                } catch (e: Exception) {
                    lastError = "open output: ${e.message}"
                    try {
                        rec.stop()
                        rec.release()
                    } catch (_: Exception) {
                    }
                    error = lastError
                    return false
                }

                stopRequested = false
                recorder = rec
                sourceUsed = source
                rateUsed = rate
                val sr = rate
                Log.i(TAG, "recording started source=$source rate=$rate -> ${output.absolutePath}")
                thread = Thread({ writeLoop(rec, raf, output, sr) }, "PulseRecWriter").also {
                    it.isDaemon = true
                    it.start()
                }
                return true
            }
        }
        error = lastError
        return false
    }

    /** Records both sides of the shared call capture, mixed to mono. */
    private fun startShared(): Boolean {
        val chunks = LinkedBlockingQueue<ByteArray>()
        var lost: String? = null
        val sink = object : CallCapture.Sink {
            override fun onAudio(data: ShortArray, frames: Int) {
                val out = ByteArray(frames * 2)
                for (i in 0 until frames) {
                    val v = (data[i * 2] + data[i * 2 + 1]).coerceIn(-32768, 32767)
                    out[i * 2] = v.toByte()
                    out[i * 2 + 1] = (v shr 8).toByte()
                }
                chunks.add(out)
            }

            override fun onLost(reason: String) {
                lost = reason
                chunks.add(ByteArray(0))
            }
        }
        val raf = try {
            RandomAccessFile(output, "rw").also {
                it.setLength(0)
                writeWavHeader(it, CallCapture.RATE, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "open output: ${e.message}")
            return false
        }
        if (!CallCapture.add(context, sink)) {
            raf.close()
            return false
        }
        stopRequested = false
        sourceUsed = MediaRecorder.AudioSource.VOICE_CALL
        rateUsed = CallCapture.RATE
        thread = Thread({
            var total = 0L
            var headerAt = 0L
            var failure: String? = null
            try {
                while (failure == null && (!stopRequested || chunks.isNotEmpty())) {
                    val c = chunks.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    if (c.isEmpty()) {
                        failure = lost
                        continue
                    }
                    raf.write(c)
                    total += c.size
                    // Keep the header valid so the file is playable even if the process dies.
                    if (total - headerAt >= CallCapture.RATE * 2L * HEADER_EVERY_S) {
                        headerAt = total
                        raf.seek(0)
                        writeWavHeader(raf, CallCapture.RATE, total)
                        raf.seek(44 + total)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "write loop error", e)
                failure = e.message ?: "write error"
            }
            CallCapture.remove(sink)
            try {
                raf.seek(0)
                writeWavHeader(raf, CallCapture.RATE, total)
                raf.close()
            } catch (_: Exception) {
            }
            thread = null
            Log.i(TAG, "recording stopped ($total bytes) -> $output")
            if (failure != null && !stopRequested) onEndedEarly(failure)
        }, "PulseRecWriter").also {
            it.isDaemon = true
            it.start()
        }
        Log.i(TAG, "recording started from the shared capture -> ${output.absolutePath}")
        return true
    }

    fun stop() {
        stopRequested = true
        val t = thread
        try {
            t?.join(1200)
        } catch (_: Exception) {
        }
        if (t != null && t.isAlive) {
            try {
                recorder?.stop()
            } catch (_: Exception) {
            }
            try {
                t.join(1500)
            } catch (_: Exception) {
            }
        }
    }

    private fun writeLoop(rec: AudioRecord, raf: RandomAccessFile, file: File, sampleRate: Int) {
        val buf = ShortArray(4096)
        val bytes = ByteArray(buf.size * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var total = 0L
        var headerAt = 0L
        var failure = "audio input lost"
        try {
            while (!stopRequested) {
                val n = try {
                    rec.read(buf, 0, buf.size)
                } catch (e: Exception) {
                    Log.w(TAG, "read failed: ${e.message}")
                    break
                }
                if (n > 0) {
                    bb.clear()
                    for (i in 0 until n) bb.putShort(buf[i])
                    raf.write(bytes, 0, n * 2)
                    total += n * 2
                    // Keep the header valid so the file is playable even if the process dies.
                    if (total - headerAt >= sampleRate * 2L * HEADER_EVERY_S) {
                        headerAt = total
                        raf.seek(0)
                        writeWavHeader(raf, sampleRate, total)
                        raf.seek(44 + total)
                    }
                } else if (n < 0) {
                    break
                } else {
                    try {
                        Thread.sleep(4)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "write loop error", e)
            failure = e.message ?: "write error"
        } finally {
            try {
                rec.stop()
            } catch (_: Exception) {
            }
            try {
                rec.release()
            } catch (_: Exception) {
            }
            try {
                raf.seek(0)
                writeWavHeader(raf, sampleRate, total)
                raf.close()
            } catch (_: Exception) {
            }
            try {
                file.setReadable(true, false)
            } catch (_: Exception) {
            }
            recorder = null
            thread = null
            Log.i(TAG, "recording stopped ($total bytes) -> $file")
            if (!stopRequested) onEndedEarly(failure)
        }
    }

    private fun writeWavHeader(raf: RandomAccessFile, sampleRate: Int, dataSize: Long) {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray(Charsets.US_ASCII))
        h.putInt((36 + dataSize).toInt())
        h.put("WAVE".toByteArray(Charsets.US_ASCII))
        h.put("fmt ".toByteArray(Charsets.US_ASCII))
        h.putInt(16)
        h.putShort(1)
        h.putShort(1)
        h.putInt(sampleRate)
        h.putInt(sampleRate * 2)
        h.putShort(2)
        h.putShort(16)
        h.put("data".toByteArray(Charsets.US_ASCII))
        h.putInt(dataSize.toInt())
        raf.write(h.array())
    }

    companion object {
        private const val TAG = "PulseRecorder"
        private const val HEADER_EVERY_S = 5
    }
}
