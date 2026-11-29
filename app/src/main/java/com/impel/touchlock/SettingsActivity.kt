package com.impel.touchlock

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The only Activity, rebuilt in the original's visual language:
 *
 *  * black canvas, charcoal cards, one amber accent;
 *  * big Cabinet Grotesk headlines with small tracked-out kickers;
 *  * amber "ON / OFF" pills instead of switches, amber CTA pills instead of buttons;
 *  * a live preview of the actual floating pill, built with the same [PillView] the overlay uses.
 *
 * No AndroidX, no Material, no XML: the whole screen is composed from [Design] in code.
 */
class SettingsActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var content: LinearLayout
    private lateinit var preview: PillView
    private lateinit var serviceToggle: Design.PillToggle
    private lateinit var serviceTitle: TextView
    private lateinit var serviceDetail: TextView

    private lateinit var timerValue: TextView
    private lateinit var timerDetail: TextView
    private lateinit var customMinutes: EditText
    private lateinit var cancelTimerButton: TextView

    private lateinit var txtSize: TextView
    private lateinit var txtAlpha: TextView
    private lateinit var txtIdleAlpha: TextView
    private lateinit var sliderIdleAlpha: Design.BrandSlider
    private lateinit var idleFadeToggle: Design.PillToggle

    private val permissionPills = mutableListOf<StatusPill>()
    private val methodRows = mutableListOf<MethodRow>()

    // Components declared by this variant. The ladder is a manifest-only build edit.
    private var declaredServices = emptySet<String>()
    private var declaredReceivers = emptySet<String>()

    private var timerTicking = false

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setBackgroundDrawable(ColorDrawable(Design.BG))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // No grey system scrim over the bottom of the black canvas.
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        buildScreen()

        // Opening the app is the natural "make sure the bubble is running" gesture. It never
        // restarts a service the user stopped explicitly (that clears bubbleEnabled).
        if (Prefs.bubbleEnabled(this) && Settings.canDrawOverlays(this) && !BubbleService.isRunning()) {
            BubbleService.start(this)
        }

        if (intent?.getBooleanExtra(EXTRA_FOCUS_TIMER, false) == true) {
            customMinutes.requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        BubbleService.setOwnUiVisible(this, true)
        refresh()
        if (SleepTimerManager(this).isActive()) startTimerTicker()
        // A just-started service becomes visible a moment later: refresh once more.
        handler.postDelayed({ if (!isFinishing) refresh() }, 700L)
    }

    override fun onPause() {
        super.onPause()
        BubbleService.setOwnUiVisible(this, false)
        stopTimerTicker()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FOCUS_TIMER, false)) {
            customMinutes.requestFocus()
            customMinutes.post { scrollToTimer() }
        }
    }

    // ------------------------------------------------------------------ screen

    /** Component class names declared in this package's manifest. */
    private fun readDeclaredComponents(flag: Int): Set<String> = try {
        val info = packageManager.getPackageInfo(packageName, flag)
        when (flag) {
            PackageManager.GET_SERVICES ->
                info.services?.mapNotNull { it.name }?.toSet() ?: emptySet()
            PackageManager.GET_RECEIVERS ->
                info.receivers?.mapNotNull { it.name }?.toSet() ?: emptySet()
            else -> emptySet()
        }
    } catch (_: Throwable) {
        // Never hide full's real controls because of a transient PackageManager failure.
        when (flag) {
            PackageManager.GET_SERVICES -> Variant.declaredServicesFallback(packageName)
            PackageManager.GET_RECEIVERS -> Variant.declaredReceiversFallback(packageName)
            else -> emptySet()
        }
    }

    private fun buildScreen() {
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(10f), dp(20f), dp(36f))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(Design.BG)
            // The bars are handled by padding the ScrollView itself; clipping keeps the scrolling
            // content from painting behind the status bar and the navigation bar.
            clipToPadding = true
            addView(content)
        }
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                top = bars.top
                bottom = maxOf(bars.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom)
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = maxOf(insets.systemWindowInsetBottom, insets.systemWindowInsetBottom)
            }
            view.setPadding(0, top, 0, bottom)
            insets
        }
        setContentView(scroll)

        declaredServices = readDeclaredComponents(PackageManager.GET_SERVICES)
        declaredReceivers = readDeclaredComponents(PackageManager.GET_RECEIVERS)

        buildHeader()
        buildHero()
        buildPermissions()
        buildTimer()
        buildPillCard()
        buildLockCard()
        buildNotes()
        buildFooter()
    }

    private fun buildHeader() {
        content.addView(Design.kicker(this, "Floating touch lock"))
        content.addView(
            Design.displayText(this, "Impel Down", 42f).apply {
                setPadding(0, dp(8f), 0, 0)
            }
        )
        content.addView(
            Design.bodyText(
                this,
                "One pill over every app. Tap to lock every touch, hold to unlock, and fall asleep on a timer.",
                13.5f,
                Design.MUTED
            ),
            lp(top = 10)
        )
    }

    private fun buildHero() {
        val card = Design.cardView(this, 18f)
        content.addView(card, lp(top = 24))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(Design.kicker(this, "Status"))
        serviceTitle = Design.displayText(this, "Bubble is off", 25f)
        left.addView(serviceTitle, lp(top = 4))
        top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        serviceToggle = Design.PillToggle(this).apply {
            onToggle = { on -> setServiceRunning(on) }
        }
        top.addView(serviceToggle)
        card.addView(top)

        serviceDetail = Design.bodyText(this, "", 12.5f, Design.MUTED)
        card.addView(serviceDetail, lp(top = 8))

        val stage = FrameLayout(this).apply {
            background = Design.rounded(0xFF050505.toInt(), dp(20f).toFloat(), dp(1f), Design.BORDER)
            setPadding(0, dp(14f), 0, dp(14f))
        }
        preview = PillView(this).apply {
            locked = true
            compact = false
            holdable = true
            hint = "Hold to unlock"
        }
        stage.addView(
            preview,
            FrameLayout.LayoutParams(dp(240f), dp(50f)).apply { gravity = Gravity.CENTER }
        )
        card.addView(stage, lp(top = 16, height = dp(116f)))

        card.addView(
            Design.bodyText(
                this,
                "Tap anywhere while locked and the pill appears — keep holding it to unlock.",
                11.5f,
                Design.MUTED_2
            ),
            lp(top = 10)
        )
        refreshPreview()
    }

    private fun buildPermissions() {
        section("Permissions", "local only")
        val card = Design.cardView(this, 16f)
        content.addView(card)

        permissionRow(
            card, "Display over other apps",
            "Required. The pill floats above every app.",
            "Granted", "Allow",
            { Settings.canDrawOverlays(this) },
            {
                openSafely(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        )

        permissionRow(
            card, "Notifications",
            "Optional. The ongoing card carries Lock, Dim and Quit.",
            "On", "Allow",
            { getSystemService(NotificationManager::class.java).areNotificationsEnabled() },
            {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                } else {
                    openSafely(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                }
            },
            divider = true
        )

        if (Variant.showsDeviceAdmin(declaredReceivers)) {
            permissionRow(
                card, "Device admin",
                "Lets the sleep timer lock the screen.",
                "Active", "Enable",
                { Locker.isAdminActive(this) },
                {
                    if (Locker.isAdminActive(this)) {
                        try {
                            getSystemService(DevicePolicyManager::class.java)
                                .removeActiveAdmin(Locker.adminComponent(this))
                            toast("Device admin removed")
                        } catch (_: Throwable) {
                        }
                        refresh()
                    } else {
                        openSafely(
                            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, Locker.adminComponent(this))
                                .putExtra(
                                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                    "Used only for the sleep timer and the “lock now” action."
                                )
                        )
                    }
                },
                divider = true
            )
        }

        if (Variant.showsAccessibility(declaredServices)) {
            permissionRow(
                card, "Accessibility",
                "Optional. Wakes the pill on any touch, locks without admin.",
                "Enabled", "Open",
                { Locker.isAccessibilityEnabled(this) },
                { openSafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                divider = true
            )
        }

        card.addView(Design.dividerMargins(this, 14f, 14f))
        val battery = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(Design.labelText(this, "Battery", 15f, Design.TEXT))
        column.addView(
            Design.bodyText(this, "Xiaomi / Oppo / Vivo / Samsung: set “No restrictions”.", 11.5f, Design.MUTED),
            lp(top = 3)
        )
        battery.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        battery.addView(neutralPill("Settings") {
            val opened = openSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            if (!opened) {
                openSafely(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.parse("package:$packageName"))
                )
            }
        })
        card.addView(battery)
    }

    private fun buildTimer() {
        section("Sleep timer", "locks the phone")
        val card = Design.cardView(this, 18f)
        content.addView(card)

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            Design.displayText(this, "Sleep timer", 20f, Design.TEXT),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        timerValue = Design.displayText(this, "Off", 20f, Design.MUTED)
        head.addView(timerValue)
        card.addView(head)

        timerDetail = Design.bodyText(this, "", 12f, Design.MUTED)
        card.addView(timerDetail, lp(top = 4))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val presets = intArrayOf(5, 10, 15, 30, 60)
        presets.forEachIndexed { index, minutes ->
            row.addView(
                Design.amberChip(this, "${minutes}m", 46f) { startTimer(minutes) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (index < presets.lastIndex) dp(6f) else 0
                }
            )
        }
        card.addView(row, lp(top = 16))

        val custom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        customMinutes = EditText(this).apply {
            setTextColor(Design.TEXT)
            setHintTextColor(Design.MUTED_2)
            textSize = 14f
            typeface = Design.medium(this@SettingsActivity)
            includeFontPadding = false
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(3))
            background = Design.rounded(Design.CARD_2, dp(14f).toFloat())
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            hint = "custom minutes"
            setSingleLine()
        }
        custom.addView(
            customMinutes,
            LinearLayout.LayoutParams(0, dp(46f), 1f).apply { marginEnd = dp(8f) }
        )
        val start = Design.amberButton(this, "Start", 46f) {
            val minutes = customMinutes.text.toString().toIntOrNull() ?: 0
            if (minutes in 1..600) startTimer(minutes)
            else toast("Enter 1 – 600 minutes")
        }
        custom.addView(start, LinearLayout.LayoutParams(dp(96f), ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(custom, lp(top = 8))

        cancelTimerButton = Design.ghostButton(this, "Cancel timer", Design.AMBER, 44f) {
            cancelTimer()
        }
        card.addView(cancelTimerButton, lp(top = 8))
    }

    private fun buildPillCard() {
        section("The pill", "live preview above")
        val card = Design.cardView(this, 18f)
        content.addView(card)

        txtSize = Design.labelText(this, "Size", 14f, Design.TEXT)
        card.addView(sliderHeader("Size", txtSize))
        val sizeSlider = Design.BrandSlider(this).apply {
            max = MAX_SIZE_DP - MIN_SIZE_DP
            setProgress(Prefs.bubbleSizeDp(this@SettingsActivity) - MIN_SIZE_DP)
            onChanged = { value ->
                Prefs.setBubbleSizeDp(this@SettingsActivity, MIN_SIZE_DP + value)
                txtSize.text = "${MIN_SIZE_DP + value} dp"
                refreshPreview()
            }
        }
        card.addView(sizeSlider, lp(top = 4))
        txtSize.text = "${Prefs.bubbleSizeDp(this)} dp"

        card.addView(Design.dividerMargins(this, 14f, 12f))

        txtAlpha = Design.labelText(this, "Opacity", 14f, Design.TEXT)
        card.addView(sliderHeader("Opacity", txtAlpha))
        val alphaSlider = Design.BrandSlider(this).apply {
            max = 70
            setProgress((Prefs.bubbleAlpha(this@SettingsActivity) * 100f).toInt() - 30)
            onChanged = { value ->
                Prefs.setBubbleAlpha(this@SettingsActivity, (value + 30) / 100f)
                txtAlpha.text = "${value + 30} %"
                refreshPreview()
            }
        }
        card.addView(alphaSlider, lp(top = 4))
        txtAlpha.text = "${(Prefs.bubbleAlpha(this) * 100).toInt()} %"

        card.addView(Design.dividerMargins(this, 14f, 12f))

        val idleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val idleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        idleCol.addView(Design.labelText(this, "Hide when idle", 14f, Design.TEXT))
        idleCol.addView(
            Design.bodyText(this, "Locked, dimmed or counting down: nothing on screen until you touch it.", 11.5f, Design.MUTED),
            lp(top = 3)
        )
        idleRow.addView(idleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        idleFadeToggle = Design.PillToggle(this).apply {
            set(Prefs.idleFade(this@SettingsActivity))
            onToggle = { on ->
                Prefs.setIdleFade(this@SettingsActivity, on)
                applyIdleAvailability()
            }
        }
        idleRow.addView(idleFadeToggle)
        card.addView(idleRow)

        txtIdleAlpha = Design.labelText(this, "Idle opacity", 14f, Design.TEXT)
        card.addView(sliderHeader("Idle opacity", txtIdleAlpha), lp(top = 20))
        sliderIdleAlpha = Design.BrandSlider(this).apply {
            max = 100
            setProgress((Prefs.idleAlpha(this@SettingsActivity) * 100f).toInt())
            onChanged = { value ->
                Prefs.setIdleAlpha(this@SettingsActivity, value / 100f)
                txtIdleAlpha.text = "$value %"
            }
        }
        card.addView(sliderIdleAlpha, lp(top = 4))
        txtIdleAlpha.text = "${(Prefs.idleAlpha(this) * 100).toInt()} %"

        card.addView(Design.dividerMargins(this, 14f, 12f))

        val bootRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bootCol.addView(Design.labelText(this, "Start after reboot", 14f, Design.TEXT))
        bootCol.addView(
            Design.bodyText(this, "Bring the pill back automatically.", 11.5f, Design.MUTED),
            lp(top = 3)
        )
        bootRow.addView(bootCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bootRow.addView(
            Design.PillToggle(this).apply {
                set(Prefs.startOnBoot(this@SettingsActivity))
                onToggle = { on -> Prefs.setStartOnBoot(this@SettingsActivity, on) }
            }
        )
        card.addView(bootRow)

        applyIdleAvailability()
    }

    private fun buildLockCard() {
        section("Screen lock", "how it locks")
        val card = Design.cardView(this, 8f)
        content.addView(card)

        methodRows.clear()
        val showAdmin = Variant.showsDeviceAdmin(declaredReceivers)
        val showA11y = Variant.showsAccessibility(declaredServices)
        if (showAdmin) {
            card.addView(
                methodRow(
                    Prefs.LOCK_METHOD_ADMIN,
                    "Device admin",
                    "lockNow() — simplest, works offline."
                )
            )
            if (showA11y) card.addView(Design.dividerMargins(this, 4f, 4f))
        }
        if (showA11y) {
            card.addView(
                methodRow(
                    Prefs.LOCK_METHOD_ACCESSIBILITY,
                    "Accessibility action",
                    "Android 9+ lock action, no device admin."
                )
            )
        }

        if (showAdmin || showA11y) card.addView(Design.dividerMargins(this, 12f, 12f))
        val zeroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(4f), dp(2f), dp(4f))
        }
        val zeroCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        zeroCol.addView(Design.labelText(this, "Try 0% brightness first", 14f, Design.TEXT))
        zeroCol.addView(
            Design.bodyText(this, "Some panels switch the display off — it self-corrects to 1%.", 11.5f, Design.MUTED),
            lp(top = 3)
        )
        zeroRow.addView(zeroCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        zeroRow.addView(
            Design.PillToggle(this).apply {
                set(Prefs.zeroBrightness(this@SettingsActivity))
                onToggle = { on -> Prefs.setZeroBrightness(this@SettingsActivity, on) }
            }
        )
        card.addView(zeroRow)
    }

    private fun buildNotes() {
        section("Good to know", "platform limits")
        val card = Design.cardView(this, 18f)
        content.addView(card)
        card.addView(
            Design.bodyText(
                this,
                "• Overlays cannot block the power button, the notification shade or the system's own gestures.\n" +
                    "• Secure windows — banks, DRM video, some system dialogs — hide the pill. Nothing crashes; it simply is not drawn there.\n" +
                    "• Without the optional accessibility service, the pill wakes on a touch of the pill itself; with it, on any touch of the screen.\n" +
                    "• The countdown repaints once per second only while it is actually on screen.",
                12f,
                Design.MUTED
            )
        )
    }

    private fun buildFooter() {
        content.addView(
            Design.kicker(this, "Impel Down ${versionName()}", Design.MUTED_2),
            lp(top = 28, bottom = 6)
        )
        content.addView(
            Design.bodyText(
                this,
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · no network permission, no wakelocks, no analytics.",
                11f,
                Design.MUTED_2
            )
        )
    }

    // ------------------------------------------------------------------ pieces

    private fun section(title: String, trailing: String? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            Design.displayText(this, title, 19f, Design.TEXT),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (trailing != null) row.addView(Design.bodyText(this, trailing, 11f, Design.MUTED_2))
        content.addView(row, lp(top = 28, bottom = 10))
    }

    private fun permissionRow(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        grantedText: String,
        missingText: String,
        granted: () -> Boolean,
        onClick: () -> Unit,
        divider: Boolean = false
    ) {
        if (divider) parent.addView(Design.dividerMargins(this, 14f, 14f))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(Design.labelText(this, title, 15f, Design.TEXT))
        column.addView(
            Design.bodyText(this, subtitle, 11.5f, Design.MUTED),
            lp(top = 3)
        )
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val pill = statusPill(missingText)
        pill.setOnClickListener { onClick() }
        row.addView(pill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10f) })

        parent.addView(row)
        permissionPills += StatusPill(pill, granted, grantedText, missingText)
    }

    private fun statusPill(label: String): TextView =
        Design.text(this, label, 12f, Design.ON_AMBER, Design.display(this)).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minWidth = dp(86f)
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            styleStatusPill(this, false)
        }

    private fun styleStatusPill(pill: TextView, granted: Boolean) {
        if (granted) {
            pill.setTextColor(Design.MUTED)
            pill.background = Design.ripple(
                Design.outline(this), Design.rounded(0xFFFFFFFF.toInt(), 1000f), 0x22FFFFFF
            )
        } else {
            pill.setTextColor(Design.ON_AMBER)
            pill.background = Design.ripple(
                Design.amberFill(), Design.rounded(Design.ON_AMBER, 1000f), 0x40FFFFFF
            )
        }
    }

    private fun neutralPill(label: String, onClick: () -> Unit): TextView =
        Design.text(this, label, 12f, Design.MUTED, Design.display(this)).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minWidth = dp(86f)
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = Design.ripple(
                Design.outline(this@SettingsActivity),
                Design.rounded(0xFFFFFFFF.toInt(), 1000f),
                0x22FFFFFF
            )
            setOnClickListener { onClick() }
        }

    private fun sliderHeader(title: String, value: TextView): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                Design.labelText(this@SettingsActivity, title, 14f, Design.TEXT),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            value.setTextColor(Design.AMBER)
            value.typeface = Design.display(this@SettingsActivity)
            value.textSize = 13f
            addView(value)
        }

    private fun methodRow(method: String, title: String, subtitle: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(12f), dp(10f), dp(12f))
            isClickable = true
            isFocusable = true
            background = Design.pressable(this@SettingsActivity, dp(18f).toFloat(), 0x1AFFFFFF)
            setOnClickListener {
                Prefs.setLockMethod(this@SettingsActivity, method)
                refreshMethodRows()
            }
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(12f) }
        }
        row.addView(dot)

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(Design.labelText(this, title, 14f, Design.TEXT))
        column.addView(Design.bodyText(this, subtitle, 11.5f, Design.MUTED), lp(top = 2))
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        methodRows += MethodRow(row, dot, method)
        return row
    }

    private fun refreshMethodRows() {
        val selected = Prefs.lockMethod(this)
        for (row in methodRows) {
            val on = row.method == selected
            row.dot.background = if (on) {
                Design.rounded(Design.AMBER, dp(8f).toFloat())
            } else {
                Design.rounded(Color.TRANSPARENT, dp(8f).toFloat(), dp(1.5f), Design.BORDER)
            }
            row.container.background = if (on) {
                Design.rounded(0x14F5C46B, dp(18f).toFloat())
            } else {
                Design.pressable(this, dp(18f).toFloat(), 0x1AFFFFFF)
            }
        }
    }

    // ------------------------------------------------------------------ state

    private fun refresh() {
        val running = BubbleService.isRunning()
        serviceToggle.set(running)
        serviceTitle.text = if (running) "Bubble is live" else "Bubble is off"
        serviceTitle.setTextColor(if (running) Design.TEXT else Design.MUTED)
        serviceDetail.text = when {
            running -> "Tap the pill to lock every touch. Hold it for the menu."
            Settings.canDrawOverlays(this) -> "Tap the ON pill to float the bubble over your apps."
            else -> "Grant “Display over other apps” below, then switch the bubble on."
        }

        for (row in permissionPills) {
            val ok = row.granted()
            row.pill.text = if (ok) row.grantedText else row.missingText
            styleStatusPill(row.pill, ok)
        }

        refreshMethodRows()
        refreshTimer()
        refreshPreview()
        applyIdleAvailability()

        idleFadeToggle.set(Prefs.idleFade(this))
        sliderIdleAlpha.setProgress((Prefs.idleAlpha(this) * 100f).toInt())
        txtIdleAlpha.text = "${(Prefs.idleAlpha(this) * 100).toInt()} %"
    }

    private fun refreshPreview() {
        val size = Ui.dp(this, Prefs.bubbleSizeDp(this).toFloat())
        val wanted = preview.measurePill(size)
        val params = preview.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.width != wanted.x || params.height != wanted.y) {
            params.width = wanted.x
            params.height = wanted.y
            preview.layoutParams = params
        }
        preview.alpha = Prefs.bubbleAlpha(this)
        preview.invalidate()
    }

    private fun refreshTimer() {
        val manager = SleepTimerManager(this)
        val active = manager.isActive()
        timerValue.text = if (active) manager.remainingLabel() else "Off"
        timerValue.setTextColor(if (active) Design.AMBER else Design.MUTED)
        timerDetail.text = if (active) {
            "The phone locks when it hits zero. Tap the pill to see it."
        } else {
            "Pick a duration — the phone locks itself when it runs out."
        }
        cancelTimerButton.visibility = if (active) View.VISIBLE else View.GONE
        if (active) startTimerTicker()
    }

    private fun applyIdleAvailability() {
        val on = Prefs.idleFade(this)
        sliderIdleAlpha.alpha = if (on) 1f else 0.35f
        sliderIdleAlpha.isEnabled = on
        txtIdleAlpha.alpha = if (on) 1f else 0.35f
    }

    private fun startTimerTicker() {
        if (timerTicking) return
        timerTicking = true
        handler.post(timerTicker)
    }

    private fun stopTimerTicker() {
        timerTicking = false
        handler.removeCallbacks(timerTicker)
    }

    private val timerTicker = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) {
                timerTicking = false
                return
            }
            refreshTimer()
            if (SleepTimerManager(this@SettingsActivity).isActive()) {
                handler.postDelayed(this, 1_000L)
            } else {
                timerTicking = false
            }
        }
    }

    // ------------------------------------------------------------------ actions

    private fun setServiceRunning(on: Boolean) {
        if (on) {
            Prefs.setBubbleEnabled(this, true)
            if (Settings.canDrawOverlays(this)) {
                BubbleService.start(this)
            } else {
                toast("Grant “Display over other apps” first")
                openSafely(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                serviceToggle.set(false)
            }
        } else {
            Prefs.setBubbleEnabled(this, false)
            stopService(Intent(this, BubbleService::class.java))
        }
        handler.postDelayed({ refresh() }, 400L)
    }

    private fun startTimer(minutes: Int) {
        if (BubbleService.isRunning()) {
            BubbleService.send(this, BubbleService.ACTION_SET_TIMER, minutes)
        } else {
            SleepTimerManager(this).set(minutes)
        }
        startTimerTicker()
        refresh()
    }

    private fun cancelTimer() {
        if (BubbleService.isRunning()) {
            BubbleService.send(this, BubbleService.ACTION_CANCEL_TIMER)
        } else {
            SleepTimerManager(this).cancel()
        }
        refresh()
    }

    private fun scrollToTimer() {
        val timerSection = timerValue.parent?.parent as? View ?: return
        timerSection.requestRectangleOnScreen(
            android.graphics.Rect(0, 0, timerSection.width, timerSection.height),
            true
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun dp(value: Float): Int = Design.dp(this, value)

    private fun lp(
        top: Int = 0,
        bottom: Int = 0,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, height
    ).apply {
        topMargin = top
        bottomMargin = bottom
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun openSafely(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: Throwable) {
        false
    }

    private class StatusPill(
        val pill: TextView,
        val granted: () -> Boolean,
        val grantedText: String,
        val missingText: String
    )

    private class MethodRow(
        val container: LinearLayout,
        val dot: View,
        val method: String
    )

    companion object {
        const val EXTRA_FOCUS_TIMER = "focus_timer"
        private const val MIN_SIZE_DP = 36
        private const val MAX_SIZE_DP = 68
    }
}
