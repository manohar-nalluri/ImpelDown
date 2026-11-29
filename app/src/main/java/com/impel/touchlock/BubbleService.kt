package com.impel.touchlock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Toast
import kotlin.math.abs

/**
 * The single long-lived component of the app. It owns:
 *
 *  * the floating pill window (always present while running),
 *  * the full-screen touch-lock window (only while locked),
 *  * the black dim window (only while dimmed),
 *  * the bottom-sheet menu (only while open),
 *  * the sleep timer and the ongoing notification.
 *
 * ## Presence
 *
 * The pill is not always-opaque. It has three presence levels, which is what makes it feel like
 * the original's floating counter rather than a permanent smudge on the screen:
 *
 *  * **visible** — resting state. Unlocked and with no timer running, the pill simply sits there
 *    (fully opaque by default; the idle-opacity setting remains for people who want less).
 *  * **peek** — while locked, dimmed or counting down, the pill is hidden and the *whole screen*
 *    is its tap target: a tap anywhere (the lock/dim window is full-screen, so this works without
 *    the accessibility service) brings it back for [PEEK_MS] at full opacity. This is why black
 *    dim is now usable: the pill pops to 100 %, never 12 %.
 *  * **hold** — while locked the revealed pill says "Hold to unlock"; keeping a finger on it
 *    fills an amber ring over [HOLD_UNLOCK_MS] and unlocks at 100 %. A tap alone never unlocks.
 *
 * Everything runs on the main looper. The only periodic work in the app is the 1 s countdown
 * repaint, and it exists only while the countdown is actually on screen.
 */
class BubbleService : Service(),
    View.OnTouchListener,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var wm: WindowManager
    private lateinit var timer: SleepTimerManager

    private var pill: PillView? = null
    private var pillParams: WindowManager.LayoutParams? = null

    private var lockOverlay: LockOverlay? = null
    private var dimOverlay: DimOverlay? = null
    private var menu: MenuSheet? = null

    private var locked = false
    private var dimmed = false
    private var dimStartedAt = 0L

    private var running = false
    private var touching = false
    private var restackPending = false
    private var dragged = false
    private var longPressFired = false
    /** True when this gesture only revealed the pill and must not also lock the screen. */
    private var revealOnlyTap = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var downX = 0
    private var downY = 0

    /** True while the pill is deliberately expanded (peek / reveal). */
    private var revealed = false

    private var fadeAnim: ValueAnimator? = null
    private var snapAnim: ValueAnimator? = null
    private var holdAnim: ValueAnimator? = null
    private var ticker: Runnable? = null
    private var screenReceiver: ScreenStateReceiver? = null

    private var a11yCheckedAt = 0L
    private var a11yEnabled = false

    private val touchSlop: Int by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        timer = SleepTimerManager(this)
        Notifier.ensureChannel(this)

        // Must happen within 5 s of startForegroundService(), before anything else can fail.
        startForegroundCompat()

        if (!Settings.canDrawOverlays(this)) {
            // Without the overlay permission there is nothing this service could do.
            Notifier.overlayNeeded(this)
            stopSelf()
            return
        }

        running = true
        timer.onChanged = {
            updateNotification()
            menu?.refreshCountdown()
            if (revealed) applyPillState()
            updateTicker()
        }
        timer.onFired = { onTimerFired() }
        SleepTimerManager.instance = timer

        Prefs.sp(this).registerOnSharedPreferenceChangeListener(this)
        addBubble()
        if (ownUiVisible) fadeTo(0f, 0L)
        instance = this
        updateNotification()

        // A timer that survived a restart deserves a first look.
        if (timer.isActive()) revealPill(STARTUP_PEEK_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) return START_NOT_STICKY

        when (intent?.action) {
            ACTION_STOP -> {
                Prefs.setBubbleEnabled(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_LOCK -> lock()
            ACTION_UNLOCK -> unlock()
            ACTION_DIM_ON -> setDim(true)
            ACTION_DIM_OFF -> setDim(false)
            ACTION_TOGGLE_LOCK -> if (locked) unlock() else lock()
            ACTION_SET_TIMER -> {
                val minutes = intent.getIntExtra(EXTRA_MINUTES, 0)
                if (minutes > 0) startTimer(minutes) else cancelTimer()
            }
            ACTION_CANCEL_TIMER -> cancelTimer()
            else -> Unit // START_STICKY restart with a null intent: the bubble is already back.
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        instance = null
        if (SleepTimerManager.instance === timer) SleepTimerManager.instance = null

        handler.removeCallbacksAndMessages(null)
        fadeAnim?.cancel()
        snapAnim?.cancel()
        holdAnim?.cancel()
        fadeAnim = null
        snapAnim = null
        holdAnim = null
        ticker = null

        menu?.dismiss()
        menu = null
        dimOverlay?.hide()
        dimOverlay = null
        lockOverlay?.hide()
        lockOverlay = null
        pill?.let { view ->
            try {
                wm.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
        }
        pill = null
        pillParams = null

        unregisterScreenReceiver()
        try {
            Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(this)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = Notifier.build(this, locked = false, dimmed = false, timerEndWallClock = 0L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(Notifier.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifier.ID, notification)
        }
    }

    // ------------------------------------------------------------------ bubble window

    private fun addBubble() {
        if (pill != null) return

        val size = Ui.dp(this, Prefs.bubbleSizeDp(this).toFloat())
        val view = PillView(this).apply {
            setOnTouchListener(this@BubbleService)
            locked = this@BubbleService.locked
            compact = true
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Not focusable => the app underneath keeps input focus and keeps playing.
            // No FLAG_NOT_TOUCH_MODAL => the bubble gets its own touches, nobody else's.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        val screen = Ui.realScreenSize(this)
        val savedX = Prefs.bubbleX(this)
        params.x = if (savedX < 0) {
            (screen.x - size) / 2
        } else {
            savedX.coerceIn(0, (screen.x - size).coerceAtLeast(0))
        }
        val savedY = Prefs.bubbleY(this)
        params.y = if (savedY < 0) {
            defaultPillY()
        } else {
            savedY.coerceIn(0, (screen.y - size).coerceAtLeast(0))
        }

        try {
            wm.addView(view, params)
        } catch (t: Throwable) {
            stopSelf()
            return
        }
        pill = view
        pillParams = params
        view.alpha = targetAlpha()
        applyPillState(fade = false)
    }

    /**
     * Top-centre, just under the status bar — the original pill's resting spot. Falls back to a
     * third of the screen when that would overlap a very tall status-bar area.
     */
    private fun defaultPillY(): Int {
        val bars = Ui.systemBars(this)
        return bars.x + Ui.dp(this, 24f)
    }

    /**
     * Re-adds every overlay so their z-order is always dim < lock < pill < sheet.
     *
     * Never call this while a finger is down: removing the bubble's window in the middle of a
     * gesture makes the input system drop/re-target the stream, which can leak the tail of the
     * gesture to the app underneath. While touching, the re-stack is deferred to ACTION_UP.
     */
    private fun restack() {
        if (touching) {
            restackPending = true
            return
        }
        val view = pill ?: return
        val params = pillParams ?: return
        try {
            wm.removeViewImmediate(view)
        } catch (_: Throwable) {
        }
        dimOverlay?.reattach()
        lockOverlay?.reattach()
        try {
            wm.addView(view, params)
            // A window re-add must not resurrect a pill that is deliberately hidden behind our
            // own settings screen (or still inside its idle peek).
            view.alpha = targetAlpha()
        } catch (_: Throwable) {
        }
        menu?.reattach()
    }

    // ------------------------------------------------------------------ presence

    /**
     * True when the pill should disappear on its own after the peek. Unlocked + idle + no timer is
     * the one state where it stays put; everything else (locked, dimmed, counting down) is a
     * "nothing on screen until you touch it" state.
     */
    private fun autoHides(): Boolean =
        Prefs.idleFade(this) && (locked || dimmed || timerPeekable())

    /**
     * A countdown can only be "peeked" if there is something to catch the touch: the lock/dim
     * window, or the accessibility service for touches anywhere else. Without either, the pill
     * stays visible with a timer so the countdown is still reachable — tapping it reveals it.
     */
    private fun timerPeekable(): Boolean = timer.isActive() && accessibilityEnabled()

    /** Cached for a few seconds: Settings.Secure is a binder call and this runs on touches. */
    private fun accessibilityEnabled(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - a11yCheckedAt > 10_000L) {
            a11yCheckedAt = now
            a11yEnabled = Locker.isAccessibilityEnabled(this)
        }
        return a11yEnabled
    }

    private fun baseAlpha(): Float = Prefs.bubbleAlpha(this)

    private fun idleTarget(): Float {
        if (!Prefs.idleFade(this)) return baseAlpha()
        if (locked || dimmed || timer.isActive()) return 0f
        return Prefs.idleAlpha(this)
    }

    private fun targetAlpha(): Float = when {
        // Our own settings screen is in front: the pill would only sit on the header.
        ownUiVisible -> 0f
        revealed -> 1f
        else -> idleTarget()
    }

    private val restRunnable = Runnable {
        if (!running) return@Runnable
        if (touching) {
            scheduleRest(1_200L)
            return@Runnable
        }
        revealed = false
        applyPillState()
    }

    private fun scheduleRest(delayMs: Long) {
        if (!running) return
        handler.removeCallbacks(restRunnable)
        handler.postDelayed(restRunnable, delayMs.coerceAtLeast(150L))
    }

    /** Show the expanded pill for [durationMs], then let it rest. */
    private fun revealPill(durationMs: Long = PEEK_MS) {
        if (!running || ownUiVisible) return
        revealed = true
        applyPillState()
        scheduleRest(durationMs)
    }

    /**
     * Called on any touch that reaches the app: the full-screen lock/dim window, the optional
     * accessibility service, or the pill itself.
     */
    private fun onScreenTouch() {
        if (!running || ownUiVisible) return
        if (autoHides()) {
            revealPill(PEEK_MS)
        } else {
            fadeTo(baseAlpha(), 120L)
            scheduleRest(idleDelay())
        }
    }

    private fun idleDelay(): Long = Prefs.idleFadeMs(this)

    /**
     * Recomputes what the pill should look like for the current state: compact disc vs capsule,
     * the countdown, the hold hint, and the final alpha. Called on every state change instead of
     * letting the states drift apart.
     */
    private fun applyPillState(fade: Boolean = true) {
        val view = pill ?: return
        val showCapsule = revealed

        view.locked = locked || dimmed
        view.holdable = showCapsule && (locked || dimmed)
        view.hint = if (view.holdable) "Hold to unlock" else null
        view.timerText = if (timer.isActive()) timer.remainingLabel() else null
        view.compact = !(showCapsule && (view.hint != null || view.timerText != null))

        resizeToContent()

        if (fade) fadeTo(targetAlpha(), PRESENCE_ANIM_MS) else view.alpha = targetAlpha()
        updateTicker()
    }

    private fun fadeTo(target: Float, duration: Long) {
        val view = pill ?: return
        fadeAnim?.cancel()
        val safe = if (target < 0.01f) 0f else target
        if (duration <= 0L || abs(view.alpha - safe) < 0.01f) {
            view.alpha = safe
            return
        }
        fadeAnim = ValueAnimator.ofFloat(view.alpha, safe).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator -> view.alpha = animator.animatedValue as Float }
            start()
        }
    }

    /** Grows/shrinks the overlay window to the pill's wanted size, keeping its centre. */
    private fun resizeToContent() {
        val view = pill ?: return
        val params = pillParams ?: return
        val size = Ui.dp(this, Prefs.bubbleSizeDp(this).toFloat())
        val wanted = view.measurePill(size)
        if (params.width == wanted.x && params.height == wanted.y) return

        val centerX = params.x + params.width / 2
        params.width = wanted.x
        params.height = wanted.y
        params.x = centerX - wanted.x / 2
        clampPill(params)
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun clampPill(params: WindowManager.LayoutParams) {
        val screen = Ui.realScreenSize(this)
        val bars = Ui.systemBars(this)
        params.x = params.x.coerceIn(0, (screen.x - params.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(
            bars.x,
            (screen.y - params.height - bars.y).coerceAtLeast(bars.x)
        )
    }

    // ------------------------------------------------------------------ countdown

    private fun updateTicker() {
        val needed = running && timer.isActive() && revealed && pill != null
        val current = ticker
        if (needed) {
            if (current == null) {
                val job = object : Runnable {
                    override fun run() {
                        if (!running || !revealed || !timer.isActive()) {
                            ticker = null
                            return
                        }
                        pill?.timerText = timer.remainingLabel()
                        resizeToContent()
                        handler.postDelayed(this, 1_000L)
                    }
                }
                ticker = job
                handler.postDelayed(job, 1_000L)
            }
        } else if (current != null) {
            handler.removeCallbacks(current)
            ticker = null
        }
    }

    // ------------------------------------------------------------------ lock / dim

    private fun lock() {
        if (locked || !running) return
        locked = true
        menu?.dismiss()
        if (lockOverlay == null) {
            lockOverlay = LockOverlay(this) { onScreenTouch() }.also { it.show() }
        }
        restack()
        revealPill(LOCK_REVEAL_MS)
        updateNotification()
    }

    private fun unlock() {
        if (!locked) return
        locked = false
        setDimInternal(false)
        lockOverlay?.hide()
        lockOverlay = null
        restack()
        revealPill(UNLOCK_REVEAL_MS)
        updateNotification()
    }

    private fun setDim(on: Boolean) {
        if (!running) return
        if (on) {
            if (!locked) lock()
            setDimInternal(true)
            revealed = true
            applyPillState()
            scheduleRest(PEEK_MS)
        } else {
            setDimInternal(false)
            revealPill(UNLOCK_REVEAL_MS)
        }
        restack()
        menu?.setDim(dimmed)
        updateNotification()
    }

    private fun setDimInternal(on: Boolean) {
        if (on == dimmed) return
        dimmed = on
        handler.removeCallbacks(zeroBrightnessWatchdog)
        if (on) {
            dimStartedAt = SystemClock.elapsedRealtime()
            dimOverlay = DimOverlay(this) { onScreenTouch() }.also { it.show(dimBrightness()) }
            if (Prefs.zeroBrightness(this)) {
                // Some panels go dark for 0f without ever broadcasting ACTION_SCREEN_OFF.
                handler.postDelayed(zeroBrightnessWatchdog, ZERO_BRIGHTNESS_PROBE_MS)
            }
        } else {
            dimOverlay?.hide()
            dimOverlay = null
        }
        updateScreenReceiver()
    }

    /**
     * Second chance at the 0f -> 1 % fallback: if the display stopped being interactive while we
     * are dimming, remember that this device treats BRIGHTNESS_OVERRIDE_OFF as "screen off".
     */
    private val zeroBrightnessWatchdog = Runnable {
        if (!dimmed) return@Runnable
        val power = getSystemService(PowerManager::class.java)
        if (!power.isInteractive) {
            Prefs.setZeroBrightness(this, false)
            dimOverlay?.setBrightness(DimOverlay.MIN_VISIBLE)
        }
    }

    private fun dimBrightness(): Float =
        // 0f is BRIGHTNESS_OVERRIDE_OFF: the documented "turn the screen off" value. We try it
        // first (it is the true minimum on panels that accept it) and the screen-off watchdog in
        // onScreenOff() learns to fall back to 1 % on devices that treat it as "display off".
        if (Prefs.zeroBrightness(this)) 0f else DimOverlay.MIN_VISIBLE

    // ------------------------------------------------------------------ touch

    //noinspection ClickableViewAccessibility
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        val params = pillParams ?: return false
        val view = pill ?: return false

        // The pill window stays mounted at alpha 0 while Settings is in front, and an invisible
        // view is still hit-testable. A tap on its old spot must not force it back to opacity.
        if (ownUiVisible && event.actionMasked == MotionEvent.ACTION_DOWN) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                dragged = false
                longPressFired = false
                downRawX = event.rawX
                downRawY = event.rawY
                downX = params.x
                downY = params.y
                snapAnim?.cancel()
                view.setPressedLook(true)
                handler.removeCallbacks(restRunnable)

                val wasRevealed = revealed
                // A hidden pill's first tap is "show me", not "act"; a resting pill's tap locks.
                revealOnlyTap = !wasRevealed && (locked || dimmed || timer.isActive())
                if (!revealed) {
                    // First touch reveals the capsule; it must not act on the same gesture.
                    revealPill(PEEK_MS)
                } else {
                    fadeTo(targetAlpha(), 100L)
                }

                if (locked || dimmed) {
                    // Reveal-then-hold in one gesture: a quick tap just reveals, holding unlocks.
                    startHoldUnlock()
                } else {
                    handler.postDelayed(longPressRunnable, HOLD_MENU_MS)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragged = true
                    handler.removeCallbacks(longPressRunnable)
                    cancelHold(reset = true)
                    view.setPressedLook(false)
                    menu?.dismiss()
                }
                if (dragged) moveBubble(downX + dx.toInt(), downY + dy.toInt())
            }

            MotionEvent.ACTION_UP -> {
                touching = false
                view.setPressedLook(false)
                handler.removeCallbacks(longPressRunnable)
                if (dragged) {
                    snapToEdge()
                } else if (locked || dimmed) {
                    cancelHold(reset = true)
                } else if (!longPressFired && !revealOnlyTap) {
                    handleTap()
                }
                revealOnlyTap = false
                if (restackPending) {
                    restackPending = false
                    restack()
                }
                scheduleRest(PEEK_MS)
            }

            MotionEvent.ACTION_CANCEL -> {
                touching = false
                revealOnlyTap = false
                view.setPressedLook(false)
                handler.removeCallbacks(longPressRunnable)
                cancelHold(reset = true)
                if (restackPending) {
                    restackPending = false
                    restack()
                }
                scheduleRest(PEEK_MS)
            }
        }
        return true
    }

    private fun handleTap() {
        if (menu?.isShown == true) {
            menu?.dismiss()
            return
        }
        // With a timer/peek state the first tap only reveals the countdown; the next one locks.
        if (!revealed && (locked || dimmed || timer.isActive())) {
            revealPill(PEEK_MS)
            return
        }
        lock()
    }

    private val longPressRunnable = Runnable {
        val view = pill ?: return@Runnable
        longPressFired = true
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (locked || dimmed) startHoldUnlock() else openMenu()
    }

    // ------------------------------------------------------------ hold to unlock

    /**
     * The deliberate unlock gesture: keep a finger on the revealed pill for [HOLD_UNLOCK_MS]
     * while the amber ring fills. Releasing early deflates the ring and does nothing.
     */
    private fun startHoldUnlock() {
        val view = pill ?: return
        if (!locked && !dimmed) return
        holdAnim?.cancel()
        longPressFired = true
        view.holdProgress = 0f
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        holdAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HOLD_UNLOCK_MS
            interpolator = LinearInterpolator()
            addUpdateListener { animator -> view.holdProgress = animator.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (view.holdProgress >= 0.999f && (locked || dimmed)) finishUnlock(view)
                }
            })
            start()
        }
    }

    private fun finishUnlock(view: PillView) {
        longPressFired = true
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        view.holdProgress = 1f
        view.showCheck = true
        handler.postDelayed({ if (pill === view) view.showCheck = false }, CHECK_FLASH_MS)
        unlock()
    }

    /** Retract the ring. [reset] also cancels the running animator. */
    private fun cancelHold(reset: Boolean) {
        val view = pill ?: return
        if (reset) {
            holdAnim?.cancel()
            holdAnim = null
        }
        if (view.holdProgress <= 0f) return
        ValueAnimator.ofFloat(view.holdProgress, 0f).apply {
            duration = 160L
            addUpdateListener { animator -> view.holdProgress = animator.animatedValue as Float }
            start()
        }
    }

    // ------------------------------------------------------------------ drag

    private fun moveBubble(x: Int, y: Int) {
        val view = pill ?: return
        val params = pillParams ?: return
        val screen = Ui.realScreenSize(this)
        val bars = Ui.systemBars(this)
        val maxX = (screen.x - params.width).coerceAtLeast(0)
        val minY = bars.x
        val maxY = (screen.y - params.height - bars.y).coerceAtLeast(minY)
        params.x = x.coerceIn(0, maxX)
        params.y = y.coerceIn(minY, maxY)
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun snapToEdge() {
        val view = pill ?: return
        val params = pillParams ?: return
        val screen = Ui.realScreenSize(this)
        val targetX = if (params.x + params.width / 2 < screen.x / 2) 0 else screen.x - params.width
        if (params.x == targetX) {
            saveBubblePosition()
            return
        }
        snapAnim?.cancel()
        snapAnim = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = SNAP_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                params.x = animator.animatedValue as Int
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Throwable) {
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = saveBubblePosition()
            })
            start()
        }
    }

    private fun saveBubblePosition() {
        val params = pillParams ?: return
        Prefs.saveBubblePosition(this, params.x, params.y)
    }

    // ------------------------------------------------------------------ menu

    private fun openMenu() {
        val sheet = menu ?: MenuSheet(
            ctx = this,
            onAction = { action -> onMenuAction(action) },
            timerLabel = { if (timer.isActive()) timer.remainingLabel() else null }
        ).also { menu = it }
        // The sheet is added after the pill, so it is already on top: no re-stack needed here.
        sheet.show()
        sheet.setDim(dimmed)
        scheduleRest(PEEK_MS)
    }

    private fun onMenuAction(action: String) {
        when {
            action == MenuSheet.ACT_DIM_ON -> setDim(true)
            action == MenuSheet.ACT_DIM_OFF -> setDim(false)
            action == MenuSheet.ACT_SETTINGS -> openSettings(focusTimer = false)
            action == MenuSheet.ACT_CUSTOM -> openSettings(focusTimer = true)
            action == MenuSheet.ACT_QUIT -> {
                Prefs.setBubbleEnabled(this, false)
                stopSelf()
            }
            action.startsWith(MenuSheet.ACT_TIMER) -> {
                val minutes = action.removePrefix(MenuSheet.ACT_TIMER).toIntOrNull() ?: 0
                if (minutes > 0) startTimer(minutes) else cancelTimer()
            }
        }
    }

    private fun openSettings(focusTimer: Boolean) {
        val intent = Intent(this, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(SettingsActivity.EXTRA_FOCUS_TIMER, focusTimer)
        try {
            startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------ sleep timer

    private fun startTimer(minutes: Int) {
        timer.set(minutes)
        updateScreenReceiver()
        updateNotification()
        menu?.refreshCountdown()
        // The pill itself now shows the countdown — no toast on top of it.
        revealPill(TIMER_REVEAL_MS)
    }

    private fun cancelTimer() {
        timer.cancel()
        updateScreenReceiver()
        updateNotification()
        menu?.refreshCountdown()
        revealPill(UNLOCK_REVEAL_MS)
    }

    /** The alarm already locked the screen in [SleepTimerReceiver]; only refresh local state. */
    private fun onTimerFired() {
        updateScreenReceiver()
        updateNotification()
        menu?.refreshCountdown()
        updateTicker()
    }

    // ------------------------------------------------------------------ screen state

    /**
     * Registered only while it can actually do something (timer running or black dim on), so the
     * app holds no receiver at all while idle.
     */
    private fun updateScreenReceiver() {
        val needed = timer.isActive() || dimmed
        if (needed && screenReceiver == null) {
            val receiver = ScreenStateReceiver { onScreenOff() }
            try {
                registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
                screenReceiver = receiver
            } catch (_: Throwable) {
            }
        } else if (!needed) {
            unregisterScreenReceiver()
        }
    }

    private fun unregisterScreenReceiver() {
        val receiver = screenReceiver ?: return
        screenReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
    }

    private fun onScreenOff() {
        if (dimmed && SystemClock.elapsedRealtime() - dimStartedAt < SCREEN_OFF_LEARN_MS) {
            // screenBrightness = 0f switched this panel off. Learn it and switch to 1 %.
            handler.removeCallbacks(zeroBrightnessWatchdog)
            Prefs.setZeroBrightness(this, false)
            dimOverlay?.setBrightness(DimOverlay.MIN_VISIBLE)
            return
        }
        // A manual screen-off cancels a pending sleep timer.
        if (timer.isActive()) cancelTimer()
    }

    // ------------------------------------------------------------------ notification / prefs

    private fun updateNotification() {
        if (!running) return
        val endWallClock = if (timer.isActive()) timer.endAtWallClock() else 0L
        val notification = Notifier.build(this, locked, dimmed, endWallClock)
        try {
            getSystemService(NotificationManager::class.java).notify(Notifier.ID, notification)
        } catch (_: Throwable) {
        }
    }

    /** Called by [SettingsActivity] while its own screen is in front. */
    private fun onOwnUiVisible(visible: Boolean) {
        revealed = false
        if (visible) {
            handler.removeCallbacks(restRunnable)
            fadeTo(0f, 140L)
        } else {
            applyPillState()
        }
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        when (key) {
            Prefs.BUBBLE_SIZE_DP -> {
                applyPillState(fade = false)
                resizeToContent()
            }
            Prefs.BUBBLE_ALPHA -> if (!touching) fadeTo(targetAlpha(), 150L)
            Prefs.IDLE_ALPHA, Prefs.IDLE_FADE -> applyPillState()
        }
    }

    private fun toast(message: String) {
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val ACTION_START = "com.impel.touchlock.action.START"
        const val ACTION_STOP = "com.impel.touchlock.action.STOP"
        const val ACTION_LOCK = "com.impel.touchlock.action.LOCK"
        const val ACTION_UNLOCK = "com.impel.touchlock.action.UNLOCK"
        const val ACTION_TOGGLE_LOCK = "com.impel.touchlock.action.TOGGLE_LOCK"
        const val ACTION_DIM_ON = "com.impel.touchlock.action.DIM_ON"
        const val ACTION_DIM_OFF = "com.impel.touchlock.action.DIM_OFF"
        const val ACTION_SET_TIMER = "com.impel.touchlock.action.SET_TIMER"
        const val ACTION_CANCEL_TIMER = "com.impel.touchlock.action.CANCEL_TIMER"
        const val EXTRA_MINUTES = "minutes"

        /** How long a screen tap keeps the pill on screen. */
        private const val PEEK_MS = 5_000L
        private const val STARTUP_PEEK_MS = 4_000L
        private const val TIMER_REVEAL_MS = 4_000L
        private const val LOCK_REVEAL_MS = 3_200L
        private const val UNLOCK_REVEAL_MS = 2_600L
        private const val HOLD_UNLOCK_MS = 1_200L
        private const val HOLD_MENU_MS = 420L
        private const val CHECK_FLASH_MS = 900L
        private const val PRESENCE_ANIM_MS = 220L
        private const val SNAP_ANIM_MS = 160L
        private const val SCREEN_OFF_LEARN_MS = 2_500L
        private const val ZERO_BRIGHTNESS_PROBE_MS = 900L

        @Volatile
        private var instance: BubbleService? = null

        /** True while our own settings screen is in front, even before the service starts. */
        @Volatile
        private var ownUiVisible = false

        fun isRunning(): Boolean = instance != null

        fun setOwnUiVisible(ctx: Context, visible: Boolean) {
            ownUiVisible = visible
            instance?.onOwnUiVisible(visible)
        }

        fun start(ctx: Context) {
            val intent = Intent(ctx, BubbleService::class.java).setAction(ACTION_START)
            // minSdk is 26, so startForegroundService is always available.
            ctx.startForegroundService(intent)
        }

        /** Sends a command to the running service; a no-op when it is not running. */
        fun send(ctx: Context, action: String, minutes: Int = 0) {
            if (instance == null) return
            val intent = Intent(ctx, BubbleService::class.java).setAction(action)
            if (minutes > 0) intent.putExtra(EXTRA_MINUTES, minutes)
            try {
                ctx.startService(intent)
            } catch (_: Throwable) {
            }
        }

        /** Called by [LockAccessibilityService] when the user touches the screen anywhere. */
        fun onUserTouchGlobal() {
            instance?.onScreenTouch()
        }
    }
}
