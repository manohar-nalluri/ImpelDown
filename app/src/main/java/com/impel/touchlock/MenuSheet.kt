package com.impel.touchlock

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The long-press menu, now a **bottom sheet** in the original's visual language:
 *
 * ```
 *  ─────────────
 *  Sleep timer              14:59
 *  The phone locks when the countdown hits zero.
 *  [ 5m ] [ 10m ] [ 15m ] [ 30m ] [ 60m ]
 *  [ Custom… ]                     [ Cancel ]
 *  ─────────────────────────────
 *  Black dim                          (ON)
 *  [ Settings ]            [ Quit bubble ]
 * ```
 *
 * It is a non-focusable overlay window with a full-screen scrim: the phone keeps playing
 * underneath, the scrim dims it exactly like the original's hide sheet, and the countdown only
 * ticks while the sheet is actually on screen.
 */
internal class MenuSheet(
    private val ctx: Context,
    private val onAction: (String) -> Unit,
    private val timerLabel: () -> String?
) {

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var root: FrameLayout? = null
    private var card: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null

    private var titleRowValue: TextView? = null
    private var subtitle: TextView? = null
    private var customButton: TextView? = null
    private var cancelButton: TextView? = null
    private var dimToggle: Design.PillToggle? = null

    val isShown: Boolean get() = root != null

    private val ticker = object : Runnable {
        override fun run() {
            if (root == null) return
            refreshCountdown()
            if (root != null) handler.postDelayed(this, 1000L)
        }
    }

    // ------------------------------------------------------------------- show

    fun show() {
        if (root != null) {
            dismiss()
            return
        }

        // A tap dismisses, but the finger-up that *opened* the sheet (whose down was on the pill)
        // must not: the scrim only acts on an up it saw a down for.
        val scrim = Scrim(ctx) { dismiss() }.apply {
            setBackgroundColor(0xA6000000.toInt())
            alpha = 0f
        }

        val sheet = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(10f), dp(20f), dp(22f))
            background = Design.card(ctx, 28f, 0xFF1C1C1C.toInt())
            isClickable = true
            setOnClickListener { /* swallow */ }
            translationY = dp(160f).toFloat()
            alpha = 0f
        }

        sheet.addView(handle())
        sheet.addView(titleRow())
        sheet.addView(textBlock())
        sheet.addView(presetRow())
        sheet.addView(secondaryRow())
        sheet.addView(Design.dividerMargins(ctx, 16f, 14f))
        sheet.addView(dimRow())
        sheet.addView(actionsRow())

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
            leftMargin = dp(12f)
            rightMargin = dp(12f)
            bottomMargin = Ui.systemBars(ctx).y + dp(12f)
        }
        scrim.addView(sheet, lp)

        val wlp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        try {
            wm.addView(scrim, wlp)
        } catch (_: Throwable) {
            return
        }
        root = scrim
        card = sheet
        params = wlp

        scrim.animate().alpha(1f).setDuration(160L).start()
        sheet.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(280L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()

        refreshCountdown()
        handler.postDelayed(ticker, 1000L)
        sheet.post { if (root != null) refreshCountdown() }
    }

    fun dismiss() {
        val r = root ?: return
        root = null
        params = null
        titleRowValue = null
        subtitle = null
        customButton = null
        cancelButton = null
        dimToggle = null
        handler.removeCallbacks(ticker)

        val sheet = card
        card = null
        r.animate().alpha(0f).setDuration(180L).start()
        if (sheet != null) {
            sheet.animate()
                .alpha(0f)
                .translationY(sheet.height.toFloat() * 0.9f)
                .setDuration(200L)
                .withEndAction { remove(r) }
                .start()
        } else {
            remove(r)
        }
    }

    private fun remove(view: View) {
        try {
            wm.removeViewImmediate(view)
        } catch (_: Throwable) {
        }
    }

    /** Keeps z-order deterministic when the service re-stacks its windows. */
    fun reattach() {
        val r = root ?: return
        val p = params ?: return
        try {
            wm.removeViewImmediate(r)
        } catch (_: Throwable) {
        }
        try {
            wm.addView(r, p)
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------- content

    private fun handle(): View = View(ctx).apply {
        background = Design.rounded(0xFF3A3A3A.toInt(), dp(2f).toFloat())
        layoutParams = LinearLayout.LayoutParams(dp(38f), dp(4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16f)
        }
    }

    private fun titleRow(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            Design.displayText(ctx, "Sleep timer", 21f, Design.TEXT),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val value = Design.displayText(ctx, "Off", 19f, Design.MUTED)
        titleRowValue = value
        addView(value)
        addView(closeButton())
    }

    private fun textBlock(): TextView = Design.bodyText(
        ctx, "The phone locks when the countdown hits zero.", 12.5f, Design.MUTED
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4f) }
        subtitle = this
    }

    private fun closeButton(): TextView = Design.text(ctx, "×", 20f, Design.MUTED, Design.medium(ctx)).apply {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        background = Design.pressable(ctx, dp(16f).toFloat())
        setOnClickListener { dismiss() }
        layoutParams = LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginStart = dp(8f) }
    }

    private fun presetRow(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16f) }

        val presets = intArrayOf(5, 10, 15, 30, 60)
        presets.forEachIndexed { index, minutes ->
            addView(
                Design.amberChip(ctx, "${minutes}m", 46f) { fire(ACT_TIMER + minutes) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (index < presets.lastIndex) dp(6f) else 0
                }
            )
        }
    }

    private fun secondaryRow(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8f) }

        val custom = Design.ghostButton(ctx, "Custom…", Design.TEXT, 44f) { fire(ACT_CUSTOM) }
        customButton = custom
        addView(custom, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6f)
        })

        val cancel = Design.ghostButton(ctx, "Cancel timer", Design.AMBER, 44f) { fire(ACT_TIMER + 0) }
        cancelButton = cancel
        addView(cancel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun dimRow(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        background = Design.pressable(ctx, dp(18f).toFloat(), 0x1AFFFFFF)
        setPadding(dp(2f), dp(3f), dp(2f), dp(3f))
        setOnClickListener { dimToggle?.let { it.set(!it.isOn, animate = true); onToggleDim(it.isOn) } }

        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(Design.labelText(ctx, "Black dim", 15f, Design.TEXT))
            addView(
                Design.bodyText(ctx, "Screen to black, touches still locked.", 12f, Design.MUTED),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2f) }
            )
        }
        addView(column, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val toggle = Design.PillToggle(ctx).apply {
            onToggle = { on -> onToggleDim(on) }
        }
        dimToggle = toggle
        addView(toggle)
    }

    /**
     * Acts (and closes) rather than toggling in place: the dim window is full-screen and goes
     * above this sheet, so the sheet has to be gone anyway. Closing on a real action also keeps
     * window re-stacking out of the middle of the touch that pressed the toggle.
     */
    private fun onToggleDim(on: Boolean) {
        fire(if (on) ACT_DIM_ON else ACT_DIM_OFF)
    }

    private fun actionsRow(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10f) }

        addView(
            Design.ghostButton(ctx, "Settings", Design.TEXT, 44f) { fire(ACT_SETTINGS) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            }
        )
        addView(
            Design.ghostButton(ctx, "Quit bubble", Design.MUTED, 44f) { fire(ACT_QUIT) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
    }

    // ------------------------------------------------------------- updates

    fun setDim(on: Boolean) {
        dimToggle?.set(on)
    }

    fun refreshCountdown() {
        val label = timerLabel()
        val active = label != null
        titleRowValue?.text = label ?: "Off"
        titleRowValue?.setTextColor(if (active) Design.AMBER else Design.MUTED)
        subtitle?.text = if (active) {
            "Running — the phone locks when it hits zero."
        } else {
            "The phone locks when the countdown hits zero."
        }
        customButton?.visibility = if (active) View.GONE else View.VISIBLE
        cancelButton?.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun fire(action: String) {
        dismiss()
        onAction(action)
    }

    /** A full-screen scrim that only dismisses on a complete tap of its own. */
    @SuppressLint("ViewConstructor")
    private class Scrim(context: Context, private val onDismiss: () -> Unit) : FrameLayout(context) {
        private var down = false

        init {
            isClickable = true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = true
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (down) onDismiss()
                    down = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    down = false
                    return true
                }
            }
            return true
        }
    }

    private fun dp(v: Float): Int = Design.dp(ctx, v)

    companion object {
        const val ACT_TIMER = "timer:"
        const val ACT_CUSTOM = "custom"
        const val ACT_DIM = "dim"
        const val ACT_DIM_ON = "dim:on"
        const val ACT_DIM_OFF = "dim:off"
        const val ACT_SETTINGS = "settings"
        const val ACT_QUIT = "quit"
    }
}
