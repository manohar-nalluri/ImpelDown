package com.impel.touchlock

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The visual language, lifted from the ReelMind / BrainPal clone:
 *
 *  * pure black canvas, slightly lifted charcoal cards, hairline borders;
 *  * one warm amber accent (peach at the top, honey at the bottom of every pill);
 *  * Cabinet Grotesk for display + buttons, Instrument Sans for body copy;
 *  * everything is a fully-rounded pill or a 26 dp card, nothing in between.
 *
 * Everything here is framework-only: shapes are built in code, so the app still ships with no
 * drawable resources and no libraries.
 */
internal object Design {

    // ------------------------------------------------------------------ palette

    const val BG = 0xFF000000.toInt()
    const val CARD = 0xFF161616.toInt()
    const val CARD_2 = 0xFF1E1E1E.toInt()
    const val BORDER = 0xFF2A2A2A.toInt()

    const val AMBER = 0xFFF5C46B.toInt()
    const val AMBER_LIGHT = 0xFFFFD9A0.toInt()
    const val AMBER_DEEP = 0xFFF0B45C.toInt()
    const val ON_AMBER = 0xFF3D2A0B.toInt()

    const val TEXT = 0xFFFFFFFF.toInt()
    const val MUTED = 0xFF8A8A8A.toInt()
    const val MUTED_2 = 0xFF5C5C5C.toInt()
    const val CREAM = 0xFFFFE9B4.toInt()

    /** The floating pill's own fill, from the original bubble. */
    const val PILL_BG = 0xFF141414.toInt()
    const val PILL_BG_LOCKED = 0xFF1A1611.toInt()

    // ------------------------------------------------------------------ metrics

    fun dp(ctx: Context, value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, ctx.resources.displayMetrics
    ).roundToInt()

    fun sp(ctx: Context, value: Float): Float = value

    // --------------------------------------------------------------------- type

    fun display(ctx: Context): Typeface =
        ctx.resources.getFont(R.font.cabinet_grotesk_extrabold)

    fun medium(ctx: Context): Typeface =
        ctx.resources.getFont(R.font.cabinet_grotesk_medium)

    fun body(ctx: Context): Typeface =
        ctx.resources.getFont(R.font.instrument_sans_regular)

    // ----------------------------------------------------------------- surfaces

    fun rounded(fill: Int, radiusPx: Float, strokePx: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = radiusPx
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    /** The amber pill: a soft top-to-bottom peach → honey gradient, like the original CTA. */
    fun amberFill(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(AMBER_LIGHT, AMBER_DEEP)
    ).apply { cornerRadius = 1000f }

    fun outline(ctx: Context, radiusPx: Float = 1000f, color: Int = BORDER): GradientDrawable =
        rounded(Color.TRANSPARENT, radiusPx, dp(ctx, 1f), color)

    fun card(ctx: Context, radiusDp: Float = 26f, fill: Int = CARD): GradientDrawable =
        rounded(fill, dp(ctx, radiusDp).toFloat())

    /** Ripple whose content is [content]; [mask] clips it to the shape (both may differ). */
    fun ripple(content: Drawable, mask: Drawable?, color: Int = 0x33FFFFFF): Drawable =
        RippleDrawable(ColorStateList.valueOf(color), content, mask)

    fun pressable(ctx: Context, radiusPx: Float, rippleColor: Int = 0x26FFFFFF): Drawable =
        ripple(
            rounded(Color.TRANSPARENT, radiusPx),
            rounded(0xFFFFFFFF.toInt(), radiusPx),
            rippleColor
        )

    // ------------------------------------------------------------------ widgets

    fun text(
        ctx: Context,
        content: CharSequence,
        sizeSp: Float,
        color: Int,
        typeface: Typeface = body(ctx)
    ): TextView = TextView(ctx).apply {
        text = content
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        setTypeface(typeface)
        includeFontPadding = false
    }

    /** Big Cabinet Grotesk headline, tight tracking like the original. */
    fun displayText(ctx: Context, content: CharSequence, sizeSp: Float, color: Int = TEXT): TextView =
        text(ctx, content, sizeSp, color, display(ctx)).apply { letterSpacing = -0.02f }

    fun labelText(ctx: Context, content: CharSequence, sizeSp: Float, color: Int = TEXT): TextView =
        text(ctx, content, sizeSp, color, medium(ctx))

    fun bodyText(ctx: Context, content: CharSequence, sizeSp: Float, color: Int = MUTED): TextView =
        text(ctx, content, sizeSp, color, body(ctx)).apply { setLineSpacing(0f, 1.18f) }

    /** Small uppercase kicker with wide tracking. */
    fun kicker(ctx: Context, content: CharSequence, color: Int = AMBER): TextView =
        labelText(ctx, content.toString().uppercase(), 10f, color).apply {
            letterSpacing = 0.18f
        }

    fun amberButton(
        ctx: Context,
        content: CharSequence,
        heightDp: Float = 52f,
        onClick: () -> Unit
    ): TextView = text(ctx, content, 16f, ON_AMBER, display(ctx)).apply {
        gravity = Gravity.CENTER
        letterSpacing = 0f
        isClickable = true
        isFocusable = true
        minHeight = dp(ctx, heightDp)
        setPadding(dp(ctx, 20f), dp(ctx, 12f), dp(ctx, 20f), dp(ctx, 12f))
        background = ripple(amberFill(), rounded(ON_AMBER, 1000f), 0x40FFFFFF)
        setOnClickListener { onClick() }
    }

    /** Compact amber pill for rows of five presets; [amberButton]'s padding would clip them. */
    fun amberChip(
        ctx: Context,
        content: CharSequence,
        heightDp: Float = 44f,
        onClick: () -> Unit
    ): TextView = text(ctx, content, 13f, ON_AMBER, display(ctx)).apply {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        minHeight = dp(ctx, heightDp)
        setPadding(dp(ctx, 6f), dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 10f))
        background = ripple(amberFill(), rounded(ON_AMBER, 1000f), 0x40FFFFFF)
        setOnClickListener { onClick() }
    }

    fun ghostButton(
        ctx: Context,
        content: CharSequence,
        color: Int = MUTED,
        heightDp: Float = 48f,
        onClick: () -> Unit
    ): TextView = text(ctx, content, 15f, color, medium(ctx)).apply {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        minHeight = dp(ctx, heightDp)
        setPadding(dp(ctx, 18f), dp(ctx, 10f), dp(ctx, 18f), dp(ctx, 10f))
        background = ripple(
            outline(ctx),
            rounded(0xFFFFFFFF.toInt(), 1000f),
            0x22FFFFFF
        )
        setOnClickListener { onClick() }
    }

    fun cardView(ctx: Context, paddingDp: Float = 18f, radiusDp: Float = 26f): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = card(ctx, radiusDp)
            setPadding(dp(ctx, paddingDp), dp(ctx, paddingDp), dp(ctx, paddingDp), dp(ctx, paddingDp))
        }

    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(BORDER)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 1f))
    }

    fun dividerMargins(ctx: Context, topDp: Float, bottomDp: Float): View =
        View(ctx).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 1f)
            ).apply {
                topMargin = dp(ctx, topDp)
                bottomMargin = dp(ctx, bottomDp)
            }
        }

    // --------------------------------------------------------------- toggles

    /**
     * The "ON / OFF" amber pill from the original's controls card. A toggle that reads like a
     * button: no switch chrome, no Material dependency.
     */
    class PillToggle(context: Context) : TextView(context) {

        var isOn: Boolean = false
            private set

        var onToggle: ((Boolean) -> Unit)? = null

        init {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Design.display(context))
            includeFontPadding = false
            letterSpacing = 0.06f
            isClickable = true
            isFocusable = true
            minWidth = Design.dp(context, 64f)
            minHeight = Design.dp(context, 36f)
            setPadding(
                Design.dp(context, 16f), Design.dp(context, 8f),
                Design.dp(context, 16f), Design.dp(context, 8f)
            )
            render()
            setOnClickListener {
                set(!isOn, animate = true)
                onToggle?.invoke(isOn)
            }
        }

        /** Programmatic update; never fires [onToggle]. */
        fun set(on: Boolean, animate: Boolean = false) {
            if (isOn == on) return
            isOn = on
            render()
            if (animate) pulse()
        }

        private fun render() {
            text = if (isOn) "ON" else "OFF"
            setTextColor(if (isOn) Design.ON_AMBER else Design.MUTED)
            background = if (isOn) {
                Design.ripple(Design.amberFill(), Design.rounded(Design.ON_AMBER, 1000f), 0x40FFFFFF)
            } else {
                Design.ripple(
                    Design.outline(context), Design.rounded(-1, 1000f), 0x22FFFFFF
                )
            }
        }

        private fun pulse() {
            animate().scaleX(0.9f).scaleY(0.9f).setDuration(70L).withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
            }.start()
        }
    }

    // ---------------------------------------------------------------- slider

    /**
     * A flat, amber-filled track with a cream knob — no AppCompat, no drawable XML, and it reads
     * correctly on the black card it sits on.
     */
    class BrandSlider(context: Context) : View(context) {

        var max: Int = 100
            set(value) { field = value.coerceAtLeast(1); invalidate() }

        var progress: Int = 0
            private set

        var onChanged: ((Int) -> Unit)? = null

        private val density = resources.displayMetrics.density
        private val pad = Design.dp(context, 12f).toFloat()
        private val knobR = Design.dp(context, 9f).toFloat()
        private val trackH = Design.dp(context, 4f).toFloat()

        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.BORDER }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.AMBER }
        private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Design.CREAM }
        private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = Design.AMBER
        }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33F5C46B }

        init {
            isClickable = true
            isFocusable = true
        }

        fun setProgress(value: Int, notify: Boolean = false, animate: Boolean = false) {
            val clamped = value.coerceIn(0, max)
            if (clamped == progress) return
            progress = clamped
            contentDescription = "${progress}%"
            invalidate()
            if (notify) onChanged?.invoke(progress)
        }

        fun fraction(): Float = progress.toFloat() / max.toFloat()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = resolveSize(Design.dp(context, 200f), widthMeasureSpec)
            val h = Design.dp(context, 34f)
            setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            trackBounds()
        }

        private fun trackBounds() {
            val left = pad + knobR
            val right = (width - pad - knobR).coerceAtLeast(left + 1f)
            fill.shader = null
            fill.color = Design.AMBER
            fill.shader = LinearGradient(
                left, 0f, right, 0f,
                Design.AMBER_DEEP, Design.AMBER_LIGHT, Shader.TileMode.CLAMP
            )
        }

        private val leftX: Float get() = pad + knobR
        private val rightX: Float get() = (width - pad - knobR).coerceAtLeast(leftX + 1f)

        override fun onDraw(canvas: Canvas) {
            val cy = height / 2f
            val l = leftX
            val r = rightX
            if (fill.shader == null) trackBounds()

            canvas.drawRoundRect(l, cy - trackH / 2f, r, cy + trackH / 2f, trackH / 2f, trackH / 2f, track)

            val x = l + (r - l) * fraction()
            if (x > l + 0.5f) {
                canvas.drawRoundRect(l, cy - trackH / 2f, x, cy + trackH / 2f, trackH / 2f, trackH / 2f, fill)
            }

            canvas.drawCircle(x, cy, knobR + 5f * density, glow)
            canvas.drawCircle(x, cy, knobR, knob)
            canvas.drawCircle(x, cy, knobR, knobRing)
        }

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var dragging = false

        /**
         * A horizontal drag is ours; a vertical drag belongs to the ScrollView. Holding off on
         * the first pixel is what keeps a scroll that happens to start on the slider from being
         * turned into a value change (and keeps the page scrollable).
         */
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isEnabled) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(event.x - downX) > touchSlop) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) update(event.x)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) update(event.x)
                    performClick()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean = super.performClick()

        private fun update(x: Float) {
            val t = ((x - leftX) / (rightX - leftX)).coerceIn(0f, 1f)
            val value = (t * max).roundToInt()
            if (value == progress) return
            progress = value
            contentDescription = "$progress%"
            invalidate()
            onChanged?.invoke(progress)
        }
    }
}
