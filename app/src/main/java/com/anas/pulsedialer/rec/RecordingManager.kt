package com.anas.pulsedialer.rec

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.anas.pulsedialer.PulseApp
import com.anas.pulsedialer.RecordingItem
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Call recording lifecycle. Recording runs in-process via InProcessRecorder using
 * the privileged CAPTURE_AUDIO_OUTPUT permission granted to this system app.
 */
object RecordingManager {
    enum class State { IDLE, STARTING, RECORDING, STOPPING }

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    var currentFile: File? = null
        private set

    @Volatile
    var errorMessage: String? = null
        private set

    @Volatile
    private var startedElapsed: Long = 0L

    @Volatile
    var recordingCallKey: Int = 0
        private set

    @Volatile
    private var failedCallKey: Int = 0

    /** Returns the call whose recording last failed, once. */
    fun takeFailedCallKey(): Int = failedCallKey.also { failedCallKey = 0 }

    @Volatile
    private var activeRecorder: InProcessRecorder? = null

    @Volatile
    private var appContext: Context? = null

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    fun init(context: Context) {
        appContext = context.applicationContext
        val dir = File(context.filesDir, "recordings")
        dir.mkdirs()
    }

    fun recordingsDir(context: Context): File = File(context.filesDir, "recordings").apply { mkdirs() }

    fun isPrivilegedRecordingAvailable(context: Context? = appContext): Boolean {
        val ctx = context ?: return false
        return ctx.checkSelfPermission(Manifest.permission.CAPTURE_AUDIO_OUTPUT) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    fun addListener(l: () -> Unit) = listeners.addIfAbsent(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    fun clearError() {
        errorMessage = null
    }

    private fun setState(s: State) {
        state = s
        main.post { listeners.forEach { it.invoke() } }
    }

    fun start(context: Context, number: String, callKey: Int = 0) {
        if (state != State.IDLE) return
        if (!isPrivilegedRecordingAvailable(context)) {
            errorMessage = "Call recording needs the privileged recording permission (CAPTURE_AUDIO_OUTPUT)"
            main.post { listeners.forEach { it.invoke() } }
            return
        }
        val app = context.applicationContext
        val dir = recordingsDir(app)
        errorMessage = null
        recordingCallKey = callKey
        setState(State.STARTING)
        val safe = number.filter { it.isDigit() || it == '+' }.take(20).ifEmpty { "unknown" }
        executor.execute {
            val file = File(dir, "rec_${System.currentTimeMillis()}_${safe}.wav")
            val rec = InProcessRecorder(file, 44100) { reason ->
                // Capture ended by itself (audio error, storage full): save what there is.
                // Via the executor, so the start task has finished publishing its state.
                executor.execute {
                    main.post {
                        if (currentFile == file && state == State.RECORDING) {
                            errorMessage = "Recording stopped: $reason"
                            failedCallKey = callKey
                            stop()
                        }
                    }
                }
            }
            if (rec.start()) {
                activeRecorder = rec
                currentFile = file
                startedElapsed = SystemClock.elapsedRealtime()
                // stop() may have been requested meanwhile; its task runs next.
                if (state == State.STARTING) setState(State.RECORDING)
            } else {
                activeRecorder = null
                currentFile = null
                errorMessage = rec.error ?: "Could not start recorder"
                failedCallKey = callKey
                if (state == State.STARTING) {
                    recordingCallKey = 0
                    setState(State.IDLE)
                }
            }
        }
    }

    fun stop() {
        if (state != State.RECORDING && state != State.STARTING) return
        setState(State.STOPPING)
        executor.execute {
            activeRecorder?.stop()
            activeRecorder = null
            currentFile = null
            startedElapsed = 0L
            recordingCallKey = 0
            setState(State.IDLE)
        }
    }

    fun stopIfActive() {
        if (state == State.RECORDING || state == State.STARTING) stop()
    }

    /** Stops the recorder if the call it was started for is no longer live. */
    fun stopIfCallGone(liveCallKeys: Set<Int>) {
        if (state != State.RECORDING && state != State.STARTING) return
        val k = recordingCallKey
        if (k != 0 && k !in liveCallKeys) stop()
    }

    fun elapsedMs(): Long = if (state == State.RECORDING) SystemClock.elapsedRealtime() - startedElapsed else 0L

    fun checkServiceAsync(onResult: (Boolean) -> Unit) {
        onResult(isPrivilegedRecordingAvailable())
    }

    fun listRecordings(context: Context): List<RecordingItem> {
        val dir = recordingsDir(context)
        val app = PulseApp.get(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.map { f ->
            val parts = f.name.removeSuffix(".wav").split("_")
            val ts = parts.getOrNull(1)?.toLongOrNull() ?: f.lastModified()
            val number = parts.drop(2).joinToString("_").takeIf { it.isNotBlank() && it != "unknown" } ?: ""
            val name = if (number.isNotEmpty()) app.contacts.lookupName(number) else null
            RecordingItem(
                file = f,
                number = number,
                name = name,
                durationMs = wavDuration(f),
                size = f.length(),
                date = ts,
            )
        }
    }

    private fun wavDuration(file: File): Long {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 44) return 0
                val h = ByteArray(44)
                raf.readFully(h)
                val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                val sr = bb.getInt(24)
                val data = bb.getInt(40).toLong() and 0xFFFFFFFFL
                val size = if (data > 0) data else raf.length() - 44
                if (sr <= 0) 0 else size * 1000L / (sr.toLong() * 2L)
            }
        } catch (_: Exception) {
            0
        }
    }
}
