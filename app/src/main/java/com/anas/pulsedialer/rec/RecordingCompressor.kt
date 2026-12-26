package com.anas.pulsedialer.rec

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Turns a finished WAV recording into AAC (.m4a), about 15 times smaller. Calls are still
 * recorded as WAV, which survives a crash mid-call; the WAV is only deleted once the new file
 * has been read back and has the full length.
 */
object RecordingCompressor {
    private const val TAG = "PulseCompress"
    private const val BIT_RATE = 48_000

    fun compress(wav: File): Boolean {
        val tmp = File(wav.path.removeSuffix(".wav") + ".tmp")
        val out = File(wav.path.removeSuffix(".wav") + ".m4a")
        return try {
            val started = System.currentTimeMillis()
            val expectedMs = encode(wav, tmp)
            val actualMs = durationMs(tmp)
            check(expectedMs > 0 && abs(expectedMs - actualMs) < 500) { "length $actualMs ms, expected $expectedMs ms" }
            val before = wav.length()
            check(before > 0) { "deleted meanwhile" }
            tmp.setLastModified(wav.lastModified())
            check(tmp.renameTo(out)) { "rename failed" }
            wav.delete()
            Log.i(TAG, "${out.name}: $before -> ${out.length()} bytes in ${System.currentTimeMillis() - started} ms")
            true
        } catch (e: Exception) {
            Log.w(TAG, "kept ${wav.name}: ${e.message}")
            tmp.delete()
            false
        }
    }

    fun durationMs(file: File): Long {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.path)
            ex.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION) / 1000
        } finally {
            ex.release()
        }
    }

    /** Returns the length of the WAV in milliseconds. */
    private fun encode(wav: File, out: File): Long = RandomAccessFile(wav, "r").use { raf ->
        val head = ByteArray(44).also { raf.readFully(it) }
        val rate = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(24)
        check(rate in 8000..48000) { "bad header" }
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val info = MediaCodec.BufferInfo()
            val buf = ByteArray(8192)
            var samples = 0L
            var track = -1
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                // Hand over as much as the encoder will take, then collect everything it has ready.
                while (!inputDone) {
                    val i = codec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val input = codec.getInputBuffer(i)!!
                    val n = raf.read(buf, 0, minOf(buf.size, input.capacity())).coerceAtLeast(0) and 1.inv()
                    val at = samples * 1_000_000 / rate
                    input.clear()
                    input.put(buf, 0, n)
                    inputDone = n == 0
                    codec.queueInputBuffer(i, 0, n, at, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    samples += n / 2
                }
                var o = codec.dequeueOutputBuffer(info, 10_000)
                while (o != MediaCodec.INFO_TRY_AGAIN_LATER && !outputDone) {
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mux.addTrack(codec.outputFormat)
                        mux.start()
                    } else if (o >= 0) {
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (info.size > 0 && !config) mux.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                        codec.releaseOutputBuffer(o, false)
                        outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    }
                    if (!outputDone) o = codec.dequeueOutputBuffer(info, 0)
                }
            }
            mux.stop()
            samples * 1000 / rate
        } finally {
            codec.release()
            muxer?.release()
        }
    }
}
