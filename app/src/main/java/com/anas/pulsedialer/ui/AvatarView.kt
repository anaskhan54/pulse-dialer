package com.anas.pulsedialer.ui

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.util.AttributeSet
import android.util.LruCache
import android.view.View
import java.util.Collections
import java.util.concurrent.Executors

object AvatarLoader {
    private val cache = object : LruCache<Long, Bitmap>(96) {}
    private val failed: MutableSet<Long> = Collections.synchronizedSet(HashSet())
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var resolver: android.content.ContentResolver? = null

    /** Bumped on [invalidate] so decodes already in flight are not cached afterwards. */
    @Volatile
    private var generation = 0

    fun init(context: Context) {
        resolver = context.applicationContext.contentResolver
    }

    /** Forgets every photo, including "has no photo", so changes are picked up. */
    fun invalidate() {
        generation++
        cache.evictAll()
        failed.clear()
    }

    fun get(contactId: Long): Bitmap? = cache.get(contactId)

    fun load(contactId: Long, onLoaded: (Bitmap?) -> Unit) {
        if (contactId <= 0) {
            onLoaded(null)
            return
        }
        cache.get(contactId)?.let {
            onLoaded(it)
            return
        }
        if (failed.contains(contactId)) {
            onLoaded(null)
            return
        }
        val res = resolver
        if (res == null) {
            onLoaded(null)
            return
        }
        val gen = generation
        executor.execute {
            var bmp: Bitmap? = null
            try {
                val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
                ContactsContract.Contacts.openContactPhotoInputStream(res, uri, true)?.use { input ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    bmp = BitmapFactory.decodeStream(input, null, opts)
                }
            } catch (_: Exception) {
            }
            if (gen == generation) {
                if (bmp != null) cache.put(contactId, bmp) else failed.add(contactId)
            }
            val result = bmp
            main.post { onLoaded(result) }
        }
    }
}

class AvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var contactId: Long = -1L
    private var displayName: String = ""
    private var bitmap: Bitmap? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val palette = intArrayOf(
        0xFF2E7D5B.toInt(),
        0xFF3F6F8F.toInt(),
        0xFF7A5C99.toInt(),
        0xFFB06A3B.toInt(),
        0xFF4F7A3F.toInt(),
        0xFF9C4F5C.toInt(),
        0xFF3E7E86.toInt(),
        0xFF8A6E2F.toInt(),
    )

    fun bind(id: Long, name: String) {
        contactId = id
        displayName = name
        bitmap = if (id > 0) AvatarLoader.get(id) else null
        invalidate()
        if (bitmap == null && id > 0) {
            AvatarLoader.load(id) { bmp ->
                post {
                    if (contactId == id && bmp != null) {
                        bitmap = bmp
                        invalidate()
                    }
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = minOf(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f

        val bmp = bitmap
        if (bmp != null) {
            paint.reset()
            paint.isAntiAlias = true
            val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = maxOf(w / bmp.width, h / bmp.height)
            val dx = (w - bmp.width * scale) / 2f
            val dy = (h - bmp.height * scale) / 2f
            val matrix = Matrix()
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            canvas.drawCircle(cx, cy, r, paint)
        } else {
            paint.reset()
            paint.isAntiAlias = true
            val hash = (contactId xor displayName.hashCode().toLong()).let { if (it < 0) -it else it }
            paint.color = palette[(hash % palette.size).toInt()]
            canvas.drawCircle(cx, cy, r, paint)

            val initials = initialsOf(displayName)
            textPaint.textSize = r * 0.82f
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(initials, cx, baseline, textPaint)
        }
    }

    private fun initialsOf(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "?"
        val first = parts[0].firstOrNull()?.uppercaseChar() ?: '?'
        if (parts.size == 1) return first.toString()
        val second = parts[1].firstOrNull()?.uppercaseChar() ?: return first.toString()
        return "$first$second"
    }
}
