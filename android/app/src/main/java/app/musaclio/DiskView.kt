package app.musaclio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Frozen v4 palette: gold = active, silver = structure, circuit blue = whisper. */
class Palette(
    val bg: Int,
    val ring: Int,
    val orbBg: Int,
    val orbBorder: Int,
    val orbText: Int,
    val orbOnBg: Int,
    val orbOnBorder: Int,
    val orbOnText: Int,
    val gold: Int,
    val title: Int,
    val sub: Int,
    val circuit: Int,
    val hubBg: Int
) {
    companion object {
        fun dark() = Palette(
            bg = Color.parseColor("#050403"),
            ring = Color.parseColor("#C7CEDB"),
            orbBg = Color.parseColor("#0B0A08"),
            orbBorder = Color.parseColor("#9AA3B2"),
            orbText = Color.parseColor("#E8EDF5"),
            orbOnBg = Color.parseColor("#3A2C07"),
            orbOnBorder = Color.parseColor("#FFD977"),
            orbOnText = Color.parseColor("#FFF3D6"),
            gold = Color.parseColor("#F5C542"),
            title = Color.parseColor("#FDF6E3"),
            sub = Color.parseColor("#9A8C6D"),
            circuit = Color.parseColor("#7DA0DC"),
            hubBg = Color.parseColor("#0A0805")
        )

        fun light() = Palette(
            bg = Color.parseColor("#F2ECDF"),
            ring = Color.parseColor("#6E6759"),
            orbBg = Color.parseColor("#FBF7EC"),
            orbBorder = Color.parseColor("#8F96A3"),
            orbText = Color.parseColor("#3C4350"),
            orbOnBg = Color.parseColor("#F5C542"),
            orbOnBorder = Color.parseColor("#8A6508"),
            orbOnText = Color.parseColor("#2C1E02"),
            gold = Color.parseColor("#B0841E"),
            title = Color.parseColor("#4A3D22"),
            sub = Color.parseColor("#7A6C4F"),
            circuit = Color.parseColor("#8A7A52"),
            hubBg = Color.parseColor("#FFFAF0")
        )
    }
}

private fun withAlpha(color: Int, alpha: Int): Int =
    Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

/**
 * The Disk: profile orbs on a ring around Clio's hub.
 * Tap an orb to select it; tap again (or Enter) to open; long-press for options;
 * the dashed orb is "+" (add), present only while there is a free slot (max 6).
 * A profile with a stored photo shows the photo as its orb face; otherwise its initial.
 */
class DiskView(
    context: Context,
    private val palette: Palette,
    private val emblem: Bitmap?
) : View(context) {

    var profiles: List<Profile> = emptyList()
        set(value) {
            field = value
            invalidate()
        }
    var selected: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    /** Decoded profile photos, keyed by profile id. */
    var photos: Map<String, Bitmap> = emptyMap()
        set(value) {
            field = value
            invalidate()
        }

    var onSelect: ((Int) -> Unit)? = null
    var onOpen: ((Int) -> Unit)? = null
    var onLongPress: ((Int) -> Unit)? = null
    var onAdd: (() -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val handler = Handler(Looper.getMainLooper())

    private var centers: List<PointF> = emptyList()
    private var orbR: Float = 0f
    private var downIndex: Int = -1
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var longFired: Boolean = false

    private val longRunnable = Runnable {
        val i = downIndex
        if (i >= 0 && i < profiles.size) {
            longFired = true
            onLongPress?.invoke(i)
        }
    }

    private fun orbCount(): Int = profiles.size + if (profiles.size < MAX_PROFILES) 1 else 0

    private fun computeCenters(d: Float): List<PointF> {
        val count = orbCount()
        if (count == 0) return emptyList()
        val cx = d / 2f
        val cy = d / 2f
        val ringR = d * 0.365f
        orbR = d * 0.082f
        val out = ArrayList<PointF>(count)
        for (i in 0 until count) {
            val a = -Math.PI / 2 + i * (2 * Math.PI / count)
            out.add(PointF(cx + (ringR * cos(a)).toFloat(), cy + (ringR * sin(a)).toFloat()))
        }
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = when {
            w == 0 -> h
            h == 0 -> w
            else -> min(w, h)
        }
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = width.toFloat()
        if (d == 0f) return
        val cx = d / 2f
        val cy = d / 2f

        // Gold aura breathing behind the disk.
        paint.shader = RadialGradient(
            cx, cy, d * 0.54f,
            withAlpha(palette.gold, 34), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, d * 0.54f, paint)
        paint.shader = null

        // Faint circuit rings (her dress, not her frame).
        paint.style = Paint.Style.STROKE
        paint.color = withAlpha(palette.circuit, 44)
        paint.strokeWidth = 2f
        paint.pathEffect = DashPathEffect(floatArrayOf(5f, 13f), 0f)
        canvas.drawCircle(cx, cy, d * 0.487f, paint)
        paint.pathEffect = DashPathEffect(floatArrayOf(26f, 12f), 6f)
        canvas.drawCircle(cx, cy, d * 0.30f, paint)
        paint.pathEffect = null
        // Dust motes.
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(palette.circuit, 88)
        val motes = arrayOf(
            floatArrayOf(0.13f, 0.15f), floatArrayOf(0.87f, 0.12f),
            floatArrayOf(0.20f, 0.88f), floatArrayOf(0.82f, 0.86f),
            floatArrayOf(0.06f, 0.55f), floatArrayOf(0.94f, 0.48f)
        )
        for (m in motes) canvas.drawCircle(m[0] * d, m[1] * d, d * 0.006f, paint)

        // The silver ring the orbs ride on.
        val ringR = d * 0.365f
        paint.style = Paint.Style.STROKE
        paint.color = withAlpha(palette.ring, 190)
        paint.strokeWidth = 3f
        canvas.drawCircle(cx, cy, ringR, paint)
        paint.color = withAlpha(palette.gold, 105)
        paint.strokeWidth = 1.5f
        canvas.drawCircle(cx, cy, ringR * 0.80f, paint)

        // Hub: her emblem crop in a gold-rimmed medallion.
        val hubR = d * 0.205f
        paint.style = Paint.Style.FILL
        paint.color = palette.hubBg
        canvas.drawCircle(cx, cy, hubR, paint)
        val bmp = emblem
        if (bmp != null) {
            val path = android.graphics.Path()
            path.addCircle(cx, cy, hubR, android.graphics.Path.Direction.CW)
            canvas.save()
            canvas.clipPath(path)
            canvas.drawBitmap(bmp, null, RectF(cx - hubR, cy - hubR, cx + hubR, cy + hubR), paint)
            canvas.restore()
        }
        paint.style = Paint.Style.STROKE
        paint.color = palette.gold
        paint.strokeWidth = 3.5f
        canvas.drawCircle(cx, cy, hubR, paint)

        // Orbs.
        centers = computeCenters(d)
        for (i in centers.indices) {
            val c = centers[i]
            val isAdd = i >= profiles.size
            val isSel = !isAdd && i == selected
            if (isSel) {
                paint.style = Paint.Style.FILL
                paint.color = withAlpha(palette.gold, 84)
                canvas.drawCircle(c.x, c.y, orbR * 1.5f, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = when {
                isAdd -> palette.bg
                isSel -> palette.orbOnBg
                else -> palette.orbBg
            }
            canvas.drawCircle(c.x, c.y, orbR, paint)

            // A stored photo becomes the orb's face, circular-cropped to fill it.
            val photoBmp = if (isAdd) null else photos[profiles[i].id]
            if (photoBmp != null) {
                val path = android.graphics.Path()
                path.addCircle(c.x, c.y, orbR, android.graphics.Path.Direction.CW)
                canvas.save()
                canvas.clipPath(path)
                canvas.drawBitmap(
                    photoBmp, null,
                    RectF(c.x - orbR, c.y - orbR, c.x + orbR, c.y + orbR), bitmapPaint
                )
                canvas.restore()
            }

            paint.style = Paint.Style.STROKE
            paint.color = when {
                isAdd -> palette.orbBorder
                isSel -> palette.orbOnBorder
                else -> palette.orbBorder
            }
            paint.strokeWidth = if (isSel) 4f else 3f
            paint.pathEffect = if (isAdd) DashPathEffect(floatArrayOf(7f, 6f), 0f) else null
            canvas.drawCircle(c.x, c.y, orbR, paint)
            paint.pathEffect = null

            if (photoBmp == null) {
                textPaint.color = when {
                    isAdd -> palette.orbText
                    isSel -> palette.orbOnText
                    else -> palette.orbText
                }
                textPaint.textSize = orbR * 0.95f
                val label = if (isAdd) "+" else
                    (profiles[i].name.trim().firstOrNull()?.uppercaseChar() ?: '?').toString()
                val baseline = c.y - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(label, c.x, baseline, textPaint)
            }

            if (isSel) {
                // Name under the chosen orb (upper half only, so it never clips).
                if (c.y <= cy) {
                    textPaint.color = palette.gold
                    textPaint.textSize = d * 0.027f
                    canvas.drawText(
                        profiles[i].name.uppercase(), c.x,
                        c.y + orbR + d * 0.045f, textPaint
                    )
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                longFired = false
                downIndex = hitIndex(event.x, event.y)
                if (downIndex >= 0 && downIndex < profiles.size) {
                    handler.postDelayed(longRunnable, 500)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (Math.abs(event.x - downX) > 28 || Math.abs(event.y - downY) > 28) {
                    handler.removeCallbacks(longRunnable)
                    downIndex = -1
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longRunnable)
                val i = downIndex
                downIndex = -1
                if (!longFired && i >= 0) {
                    performClick()
                    if (i >= profiles.size) {
                        onAdd?.invoke()
                    } else if (i == selected) {
                        onOpen?.invoke(i)
                    } else {
                        onSelect?.invoke(i)
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longRunnable)
                downIndex = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun hitIndex(x: Float, y: Float): Int {
        for (i in centers.indices) {
            val c = centers[i]
            val dx = x - c.x
            val dy = y - c.y
            if (dx * dx + dy * dy <= (orbR * 1.35f) * (orbR * 1.35f)) return i
        }
        return -1
    }

    companion object {
        const val MAX_PROFILES = 6
    }
}
