package com.impel.touchlock

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.ceil

/**
 * The floating pill, drawn entirely on a Canvas: no bitmap, no XML drawable, no child views.
 *
 * Three shapes, one view:
 *
 *  * **compact** — a 1:1 dark disc with a cream padlock; the resting state;
 *  * **capsule** — the same disc stretched into a pill showing `Hold to unlock` and/or the sleep
 *    timer countdown;
 *  * **hold** — while a finger stays down on a locked pill, an amber ring fills around the glyph
 *    so the 1.2 s unlock gesture has a visible, satisfying progress indicator.
 *
 * `alpha` is animated by the service for the idle peek; alpha does not affect hit testing, so a
 * fully hidden pill can still be tapped to bring itself back.
 */
class PillView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val displayType = Design.display(context)
    private val mediumType = Design.medium(context)

    // ------------------------------------------------------------------ state

    var locked: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** True while the pill shows the "hold to unlock" affordance and the progress ring. */
    var holdable: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var holdProgress: Float = 0f
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (field != next) {
                field = next
                invalidate()
            }
        }

    /** "Hold to unlock", or null. */
    var hint: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** "14:59", or null. */
    var timerText: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Collapsed disc while true, stretched capsule while false. */
    var compact: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Momentary check glyph after a successful unlock. */
    var showCheck: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Dipped size while a finger is down: the pill feels pressed. */
    private var pressed = false

    // ----------------------------------------------------------------- paints

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Design.CREAM
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Design.CREAM
    }
    private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = displayType
        color = Design.AMBER
        letterSpacing = 0.01f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mediumType
        color = 0xFFA39B8D.toInt()
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0x2EFFFFFF
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Design.AMBER
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.MUTED_2 }

    private val body = RectF()
    private val checkPath = Path()

    // ---------------------------------------------------------------- measure

    /**
     * The exact window size this pill wants, in px. Called by the service before every layout pass
     * so the overlay window never has to use WRAP_CONTENT (which fights LAYOUT_NO_LIMITS).
     */
    fun measurePill(sizePx: Int): Point {
        val h = sizePx
        if (compact) return Point(h, h)
        val pad = h * 0.34f
        val glyphArea = h * 0.56f
        val gap = h * 0.22f
        var w = pad + glyphArea + gap
        val timer = timerText
        val label = hint
        if (timer != null) {
            timerPaint.textSize = h * 0.34f
            w += textWidth(timer, timerPaint)
        }
        if (label != null) {
            if (timer != null) w += h * 0.18f
            hintPaint.textSize = h * 0.26f
            w += hintPaint.measureText(label)
        }
        w += pad
        val maxWidth = resources.displayMetrics.widthPixels - Design.dp(context, 16f).toFloat()
        return Point(ceil(w.coerceAtMost(maxWidth)).toInt(), h)
    }

    /**
     * Countdowns change width every second with proportional digits. Measure a fixed-width sample
     * so the capsule doesn't twitch (or re-layout the overlay window) on every tick.
     */
    private fun textWidth(text: String, paint: Paint): Float {
        val sample = if (text.count { it == ':' } >= 2) "0:00:00" else "00:00"
        return maxOf(paint.measureText(text), paint.measureText(sample))
    }

    // ------------------------------------------------------------------- draw

    private var shaderH = -1f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shaderH = -1f
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = h / 2f
        val inset = 1f * density

        if (shaderH != h) {
            shaderH = h
            val top = if (locked) 0xFF221D15.toInt() else 0xFF1C1C1C.toInt()
            val bottom = if (locked) 0xFF120F0A.toInt() else 0xFF0E0E0E.toInt()
            bgPaint.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
        }

        val scale = if (pressed) 0.96f else 1f
        val cx = w / 2f
        val cy = h / 2f
        val save = canvas.save()
        canvas.scale(scale, scale, cx, cy)

        body.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(body, radius, radius, bgPaint)

        borderPaint.strokeWidth = 1f * density
        borderPaint.color = when {
            holdProgress > 0f -> Design.AMBER
            locked -> 0x59F5C46B
            else -> 0x26FFFFFF
        }
        canvas.drawRoundRect(body, radius, radius, borderPaint)

        if (compact) {
            drawCompact(canvas, cx, cy, h)
        } else {
            drawCapsule(canvas, w, h, cy)
        }

        canvas.restoreToCount(save)
    }

    // --------------------------------------------------------------- compact

    private fun drawCompact(canvas: Canvas, cx: Float, cy: Float, h: Float) {
        val s = h * 0.46f
        if (showCheck) drawCheck(canvas, cx, cy, s) else drawPadlock(canvas, cx, cy, s)
    }

    // --------------------------------------------------------------- capsule

    private fun drawCapsule(canvas: Canvas, w: Float, h: Float, cy: Float) {
        val pad = h * 0.34f
        val glyphArea = h * 0.56f
        val gap = h * 0.22f
        val gx = pad + glyphArea / 2f

        if (holdable) drawHoldRing(canvas, gx, cy, glyphArea / 2f, h)

        val s = h * 0.44f
        if (showCheck) drawCheck(canvas, gx, cy, s) else drawPadlock(canvas, gx, cy, s)

        var x = pad + glyphArea + gap
        val timer = timerText
        val label = hint

        if (timer != null) {
            timerPaint.textSize = h * 0.34f
            timerPaint.color = if (holdProgress > 0f) Design.AMBER_LIGHT else Design.AMBER
            val width = textWidth(timer, timerPaint)
            val baseline = cy - (timerPaint.fontMetrics.ascent + timerPaint.fontMetrics.descent) / 2f
            canvas.drawText(timer, x, baseline, timerPaint)
            x += width
        }

        if (label != null) {
            if (timer != null) {
                canvas.drawCircle(x + h * 0.09f, cy, h * 0.025f, dotPaint)
                x += h * 0.18f
            }
            hintPaint.textSize = h * 0.26f
            hintPaint.color = when {
                holdProgress > 0f -> Design.AMBER_LIGHT
                holdable -> 0xFFBDB3A2.toInt()
                else -> 0xFFA39B8D.toInt()
            }
            val baseline = cy - (hintPaint.fontMetrics.ascent + hintPaint.fontMetrics.descent) / 2f
            canvas.drawText(label, x, baseline, hintPaint)
        }
    }

    /** Faint full ring at rest, amber sweep while the finger is down. */
    private fun drawHoldRing(canvas: Canvas, cx: Float, cy: Float, r: Float, h: Float) {
        val stroke = 1.6f * density
        trackPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke
        canvas.drawCircle(cx, cy, r, trackPaint)
        if (holdProgress > 0f) {
            val box = RectF(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(box, -90f, 360f * holdProgress, false, arcPaint)
        }
    }

    // ----------------------------------------------------------------- glyph

    private fun drawPadlock(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val color = when {
            holdProgress > 0f -> Design.AMBER_LIGHT
            locked -> Design.AMBER
            else -> Design.CREAM
        }
        glyphPaint.color = color

        val bodyW = s
        val bodyH = s * 0.68f
        val top = cy - s * 0.06f
        val corner = s * 0.13f
        canvas.drawRoundRect(
            cx - bodyW / 2f, top, cx + bodyW / 2f, top + bodyH,
            corner, corner, glyphPaint
        )

        // Shackle: a half circle sitting on top of the body.
        val sr = s * 0.33f
        strokePaint.strokeWidth = s * 0.17f
        strokePaint.color = color
        val shackle = RectF(cx - sr, top - sr, cx + sr, top + sr)
        canvas.drawArc(shackle, 180f, 180f, false, strokePaint)

        // Keyhole, a shade darker than the body so the glyph reads at 20 dp.
        glyphPaint.color = if (locked) 0xFF161009.toInt() else 0xFF151515.toInt()
        val kh = cy + s * 0.16f
        canvas.drawCircle(cx, kh, s * 0.075f, glyphPaint)
        canvas.drawRoundRect(
            cx - s * 0.045f, kh, cx + s * 0.045f, kh + s * 0.17f,
            s * 0.045f, s * 0.045f, glyphPaint
        )
    }

    private fun drawCheck(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        checkPath.reset()
        checkPath.moveTo(cx - s * 0.34f, cy + s * 0.02f)
        checkPath.lineTo(cx - s * 0.06f, cy + s * 0.28f)
        checkPath.lineTo(cx + s * 0.38f, cy - s * 0.26f)
        strokePaint.strokeWidth = s * 0.18f
        strokePaint.color = Design.AMBER
        canvas.drawPath(checkPath, strokePaint)
    }

    // --------------------------------------------------------------- touches

    /** Pressed look for the finger-down frame; ignored while the finger is dragging. */
    fun setPressedLook(p: Boolean) {
        if (pressed == p) return
        pressed = p
        invalidate()
    }
}
