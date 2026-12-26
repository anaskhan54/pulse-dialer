package com.anas.pulsedialer

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import java.util.concurrent.Executors

class CallLogStore(private val context: Context) {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var observer: ContentObserver? = null
    private var changeListener: (() -> Unit)? = null
    private val notifyChange = Runnable { changeListener?.invoke() }

    /** Calls [onChange] on the main thread when the call log changes. Needs READ_CALL_LOG. */
    fun observe(onChange: () -> Unit) {
        changeListener = onChange
        if (observer != null) return
        val o = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                main.removeCallbacks(notifyChange)
                main.postDelayed(notifyChange, 150)
            }
        }
        try {
            context.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, o)
            observer = o
        } catch (_: Exception) {
        }
    }

    /** Ignored if another activity instance has started observing since. */
    fun stopObserving(onChange: () -> Unit) {
        if (changeListener !== onChange) return
        changeListener = null
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        observer = null
    }

    fun loadAsync(onLoaded: (List<CallEntry>) -> Unit) {
        executor.execute {
            val out = ArrayList<CallEntry>(128)
            try {
                val projection = arrayOf(
                    CallLog.Calls._ID,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                )
                context.contentResolver.query(
                    CallLog.Calls.CONTENT_URI, projection, null, null,
                    CallLog.Calls.DATE + " DESC"
                )?.use { c ->
                    while (c.moveToNext() && out.size < 500) {
                        val number = c.getString(1) ?: continue
                        out.add(
                            CallEntry(
                                id = c.getLong(0),
                                number = number,
                                cachedName = c.getString(2),
                                type = c.getInt(3),
                                date = c.getLong(4),
                                duration = c.getLong(5),
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
            main.post { onLoaded(out) }
        }
    }

    fun clearAsync(onDone: () -> Unit) {
        executor.execute {
            try {
                context.contentResolver.delete(CallLog.Calls.CONTENT_URI, null, null)
            } catch (_: Exception) {
            }
            main.post(onDone)
        }
    }
}
