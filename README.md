# Impel Down — a floating touch lock for Android

A single floating pill over every app. Tap it and every touch on the screen is absorbed —
like YouTube's lock button, but system-wide. It ships with a sleep timer that locks the phone
and a "black dim" mode for listening with the screen dark and touches still locked.

The whole interface — the pill, the bottom sheet and the settings screen — follows the design
language of the BrainPal / ReelMind clone in `testing/rca/brainpal-clone`: a pure black canvas,
warm amber accents, Cabinet Grotesk display type, Instrument Sans body copy, fully-rounded pills,
26 dp cards and a floating pill that is only on screen when it has something to say.

**By the numbers:** one foreground service, **zero third-party libraries**, no AndroidX, no
Compose, no network permission, no wakelocks, no polling. Release APK ≈ **154 KB**, and
`batterystats` records *no work at all* across a 4-minute idle window.

---

## Screens

| | | |
|---|---|---|
| ![Settings](shots/settings-top.png) | ![Bottom sheet](shots/sheet.png) | ![Hold to unlock](shots/hold-to-unlock.png) |
| **Settings** — cards, amber pills, live pill preview | **Long-press sheet** — timer, dim, settings | **Locked** — tap anywhere, then hold |
| ![Countdown](shots/countdown.png) | ![Black dim](shots/black-dim.png) | ![Resting pill](shots/pill.png) |
| **Countdown** — tap to peek the timer | **Black dim** — 100 % pill on black | **Resting pill** — top-centre, draggable |

---

## 1. Build

Requirements: JDK 17+ and an Android SDK with **platform 35** and **build-tools 35.0.1**.
Nothing else is downloaded for the app itself — it has **no runtime dependencies**. The only
build dependency is JUnit, declared in `testImplementation` for the local unit suite; it is never
packaged into the APK. The three typefaces
(Cabinet Grotesk Extrabold/Medium and Instrument Sans Regular) live in `res/font/` and are the
only binary assets in the app.

```bash
./gradlew assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
./gradlew assembleDebug          # -> app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` must point at your SDK (`sdk.dir=/path/to/Android/sdk`); Android Studio
writes it for you.

### Signing

Release builds are signed with a **real certificate**, not the Android Debug one, and carry all
three signature schemes (v1 JAR + v2 + v3). That combination is what makes sideloading reliable:
Play Protect and several OEM installers reject debug-signed, v2-only APKs with a bare
*"App not installed"*.

`keystore.properties` (git-ignored) points at the keystore:

```properties
storeFile=keystore/release.jks
storePassword=impeldown
keyAlias=impeldown
keyPassword=impeldown
```

The bundled `keystore/release.jks` is a **self-signed development certificate** so that
`assembleRelease` works out of the box. Replace it before publishing anywhere:

```bash
keytool -genkeypair -v -keystore keystore/release.jks -storetype PKCS12 \
        -storepass <password> -keypass <password> -alias <alias> \
        -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 10000 \
        -dname "CN=Your Name, O=Your Org, C=US"
```

If `keystore.properties` is missing, the build still succeeds and silently falls back to the debug
key — installable, but flagged as untrusted by Play Protect on many phones.

R8 minification and resource shrinking are on for release (see the size table in §6).

---

## 2. Install and grant permissions

The app needs **no root** and **no network**. Four grants, all revocable:

| Permission | Why | How |
|---|---|---|
| **Display over other apps** (`SYSTEM_ALERT_WINDOW`) | draws the pill / lock / dim windows | required |
| **Notifications** (Android 13+) | shows the ongoing notification and its *Unlock* action | recommended |
| **Device admin** | `lockNow()` for the sleep timer | recommended (or use accessibility) |
| **Accessibility service** | optional alternative lock action, and wake-on-any-touch | optional |

The settings screen walks through all four with live status. From the command line:

```bash
# -i com.android.vending keeps the accessibility toggle usable on Android 13+ (restricted settings)
adb install -r -i com.android.vending app/build/outputs/apk/release/app-release.apk
adb shell appops set com.impel.touchlock SYSTEM_ALERT_WINDOW allow
adb shell pm grant com.impel.touchlock android.permission.POST_NOTIFICATIONS
adb shell dpm set-active-admin com.impel.touchlock/.LockDeviceAdminReceiver
```

> The `BubbleService` is deliberately **not exported**, so `adb shell am start-foreground-service`
> cannot start it — opening the app is the supported entry point.

### If the phone says "App not installed"

The APK is signed with a real certificate and carries v1 + v2 + v3 signatures, which removes the
usual cause (Play Protect rejecting an *Android Debug* signed, v2-only APK). If it still refuses:

1. **Uninstall first.** `Settings → Apps → Impel Down → Uninstall`. A half-finished earlier attempt
   with a different signature blocks reinstalls until it is removed.
2. **Let adb tell you why** — it prints the exact `INSTALL_FAILED_*` reason instead of a generic message:
   ```bash
   adb install -r ImpelDown.apk
   # e.g. INSTALL_FAILED_UPDATE_INCOMPATIBLE, INSTALL_FAILED_VERIFICATION_FAILURE,
   #      INSTALL_PARSE_FAILED_NO_CERTIFICATES, INSTALL_FAILED_INSUFFICIENT_STORAGE
   ```
3. **Play Protect**: Play Store → profile picture → Play Protect → ⚙ → temporarily turn off
   *Scan apps with Play Protect*, install, then switch it back on.
4. **"Install unknown apps"** must be allowed for the app you are installing *from*.
5. **Transfer the file, don't forward it.** Chat apps sometimes rename `.apk` to `.apk.1` or truncate it.
6. **Android 8.0 or newer is required** (`minSdk 26`). On Android 7 or older the installer reports
   the same "App not installed" message.

### Download the APK straight to the phone

`dist/` holds a ladder of builds, from full function down to least privilege. **Try them in order**
— keep the first one Play Protect accepts. Each has its own package name and label, so they can
coexist on the phone and you can tell them apart.

| File | Package | Accessibility | Device admin | Sleep timer locks the phone? | Settings shows |
|---|---|---|---|---|---|
| `dist/ImpelDown.apk` | `com.impel.touchlock` | yes | yes | yes | every permission / lock row |
| `dist/ImpelDown-lite.apk` | `com.impel.impeldown.lite` | **no** | yes | yes | no Accessibility row |
| `dist/ImpelDown-min.apk` | `com.impel.impeldown.min` | **no** | **no** | no — counts down and notifies only | neither Accessibility nor Device admin row |

Settings derives those extra rows from the components actually declared in its own manifest, so
lite/min no longer offer an *Accessibility → Open* control for a service they do not ship, and min
no longer offers a *Device admin → Enable* control or an *Accessibility action* lock method. The
live pill preview in the status card is present on all three variants.

```
https://github.com/manohar-nalluri/ImpelDown/raw/main/dist/ImpelDown.apk
https://github.com/manohar-nalluri/ImpelDown/raw/main/dist/ImpelDown-lite.apk
https://github.com/manohar-nalluri/ImpelDown/raw/main/dist/ImpelDown-min.apk
```

**Why the ladder exists.** Google Play Protect hard-blocks sideloaded APKs it has never seen when
they declare the same capabilities malware wants. Three matter here: the **accessibility service**
(can read screen content — Play Protect describes it as "access to sensitive data"), **device
admin** (`force-lock`) and `SYSTEM_ALERT_WINDOW`. `-lite` drops the accessibility service, `-min`
drops device admin as well. The overlay permission cannot be dropped — it *is* the app.

The variants are produced by temporary edits — a different `applicationId`, `versionName` suffix,
app label, and the manifest blocks above — which are reverted before committing, so the tracked
source remains a single clean tree. Derive the `-lite` / `-min` suffix from the tree's current
`versionName` rather than hard-coding an old one (any local rebuild helper must do this). Only
`dist/*.apk` is un-ignored; refresh those files in a release ticket, never in a fix-only one.

---

## 3. Using it

| Gesture | Result |
|---|---|
| **Tap the pill** | lock every touch |
| **Tap anywhere while locked** | the pill slides back in, expanded, saying *Hold to unlock* |
| **Hold the pill (~1.2 s) while locked** | unlock — an amber ring fills around the padlock |
| **Hold the pill (~0.4 s) while unlocked** | open the bottom sheet: sleep timer, black dim, settings, quit |
| **Drag the pill** | move it; on release it snaps to the nearest edge and remembers the spot |
| **Notification** | Lock / Unlock, Black dim, Quit — the escape hatch |

### 3.1 The floating pill

One `TYPE_APPLICATION_OVERLAY` window owned by one foreground service. The pill is drawn on a
`Canvas` (`PillView`): no bitmap, no child views, no XML. It has three shapes:

* **compact** — the resting disc: dark warm gradient, hairline border, cream padlock;
* **capsule** — `🌙 14:59` and/or `Hold to unlock`, Cabinet Grotesk, amber countdown;
* **hold** — a 1.2 s amber progress ring around the padlock while the finger stays down.

Presence is the part that makes it feel like the original counter rather than a permanent smudge:

| State | Presence |
|---|---|
| Unlocked, no timer | **visible**, fully opaque, compact |
| Locked or dimmed | **hidden**; any touch on the screen reveals it for 5 s at **100 %** |
| Sleep timer running, accessibility on | hidden; a touch reveals the countdown for 5 s |
| Sleep timer running, no accessibility | stays visible and compact; tap it to bring back the countdown |
| Own settings screen in front | hidden on **all three variants** — the pill window stays mounted at alpha 0 and ignores taps; the preview inside the app shows the pill instead |

There is no semi-transparent idle state any more. The fade-to-12 % behaviour of 1.0 was the reason
the pill disappeared into a black dim; the app now either shows the pill at full opacity or removes
it from view. The opacity sliders remain for anyone who wants the old, softer look.

Because the hidden pill window is still hit-testable, a tap landing on its old spot while Settings
is in front is ignored rather than forcing it back to opacity, and every re-stack of the windows
(timer, lock, dim) re-applies that same hidden alpha.

The idle delay is 2 s and the peek is 5 s; both are constants in `BubbleService`
(`PEEK_MS`, `idleDelay`). The pill can always be dragged; its position survives a process restart.

### 3.2 Touch lock

A second, full-screen, transparent `TYPE_APPLICATION_OVERLAY` window whose view returns `true`
from `onTouchEvent` for every event, so nothing is ever passed to the app underneath. It is
`FLAG_NOT_FOCUSABLE` (the app underneath keeps playing) and modal, so every touch inside the
display is delivered to it first, status and navigation areas included.

That full-screen window is also the **tap target for the reveal**: its `ACTION_DOWN` wakes the
pill, which is why tap-to-see-the-pill works without the optional accessibility service. While
locked, a single tap never unlocks — only the deliberate 1.2 s hold does, and the ring shows the
progress.

### 3.3 Sleep timer

Presets 5 / 10 / 15 / 30 / 60 min plus a custom value, from either the bottom sheet or the
settings screen. The timer is implemented with **two complementary triggers and no polling**:

1. one main-looper `Handler.postDelayed` — exact while the process is alive (the normal case,
   since the service runs continuously), costing nothing;
2. one `AlarmManager.setAndAllowWhileIdle` alarm — the backstop for process death and deep doze.

`setAndAllowWhileIdle` (not `setExactAndAllowWhileIdle`) is used on purpose so the app needs no
`SCHEDULE_EXACT_ALARM` permission; being inexact is exactly why it is only the backstop. Whichever
trigger fires first wins, and the path is idempotent, so the screen is locked once.

The remaining time is painted on the pill as a capsule (`14:59`), but only while it is actually
on screen: the 1 s repaint is started when the countdown is revealed and stopped the moment the
pill hides or the timer ends. The ongoing notification renders the same countdown with the
**system chronometer** (`setUsesChronometer` + `setChronometerCountDown`), so the shade updates
without a single app wake-up.

The phone is locked through **device admin `lockNow()`** by default, or through
`AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN` (Android 9+) if you pick that method in settings.
A manual screen-off cancels a pending timer.

### 3.4 Black dim

A full-screen opaque black window plus `WindowManager.LayoutParams.screenBrightness` at the
minimum. Because `WRITE_SETTINGS` is **not** requested, the override applies only while the window
is visible; the user's brightness setting is never modified and comes back automatically.

In dim, the pill was previously left at 12 % opacity, which made it impossible to find on a black
screen. Now a tap anywhere on the black screen brings the pill back **fully opaque** for 5 s,
showing *Hold to unlock* (and the countdown if a timer is running). Hold it to get out of dim.

`0f` is `BRIGHTNESS_OVERRIDE_OFF` — the documented "turn the screen off" value — so the app tries
it first and self-corrects: if the panel goes dark (either an `ACTION_SCREEN_OFF` within 2.5 s or a
900 ms `PowerManager.isInteractive()` probe), it flips the setting to `0.01f` and remembers that for
next time. The checkbox in settings controls this.

### 3.5 Settings

One plain `Activity` (`android.widget`, framework theme, no AppCompat), but built entirely in code
from the same `Design` tokens as the overlays: black canvas, `#161616` cards with 26 dp corners,
amber `ON / OFF` pills instead of switches, `BrandSlider` tracks, and Cabinet Grotesk headlines.

* **Status card** — bubble live/off, an ON/OFF pill, and a live preview of the actual `PillView`
  showing the hold-to-unlock capsule.
* **Permissions** — overlay, notifications, device admin, accessibility and battery, each with a
  live `Granted / Allow` pill.
* **Sleep timer** — presets, custom minutes and a live countdown.
* **The pill** — size (36–68 dp), opacity, hide-when-idle, idle opacity, start after reboot.
* **Screen lock** — device admin vs accessibility action, and the 0 % brightness experiment.
* **Good to know** — the platform limits, in the same card language.

Everything updates live: the sliders resize the preview pill, and the service observes
SharedPreferences changes so the floating pill follows immediately.

---

## 4. Project layout

```
app/src/main/
├── AndroidManifest.xml                 only the 5 permissions that are actually used
├── java/com/impel/touchlock/
│   ├── BubbleService.kt                the single foreground service; presence, gestures, timer
│   ├── PillView.kt                     Canvas-drawn pill: compact / capsule / hold ring / countdown
│   ├── Variant.kt                      which optional components this build declares (ladder rows)
│   ├── Design.kt                       palette, type, cards, amber pills, toggle, slider
│   ├── MenuSheet.kt                    long-press bottom sheet (timer / dim / settings / quit)
│   ├── LockOverlay.kt                  full-screen touch absorber + reveal-on-tap callback
│   ├── DimOverlay.kt                   black window + screenBrightness override
│   ├── SleepTimerManager.kt            Handler + AlarmManager, no polling
│   ├── SleepTimerReceiver.kt           alarm backstop -> lockNow()
│   ├── ScreenStateReceiver.kt          dynamic, registered only while timer/dim is active
│   ├── LockDeviceAdminReceiver.kt      device-admin declaration
│   ├── Locker.kt                       one "lock the phone" call, two mechanisms
│   ├── LockAccessibilityService.kt     optional lock action + touch-to-wake hint
│   ├── BootReceiver.kt                 optional start on boot
│   ├── Notifier.kt                     one low-importance ongoing notification
│   ├── Prefs.kt                        all persistent state, one SharedPreferences file
│   ├── Ui.kt                           dp / insets / rounded-drawable helpers
│   └── SettingsActivity.kt             the only Activity, built from Design in code
└── res/                                3 fonts, 2 vector drawables, strings/themes/colors
```

Everything — pill, lock, dim, sheet, timer, notification — is owned by the single
`BubbleService`; there is no second service, no thread, no coroutine and no library.

Idle-time cost is zero by construction: no polling loops, no wakelocks, no live animations, and
the lock/dim/sheet windows exist only while they are actually shown (they are removed from
`WindowManager`, not hidden). The only periodic work is the 1 s countdown repaint, and it exists
only while the countdown is on screen.

---

## 5. Testing

Run the reusable unit suite first — it needs no device and pins the design-token contract and the
capability ladder the settings screen exposes:

```bash
./gradlew :app:testDebugUnitTest
```

Only new behaviour, test changes and paths a unit test cannot reach (overlays, device-admin
lock, timers, sideloading) need the device checks below. Everything below was exercised on a
headless **Android 15 (API 35)** emulator, arm64.

```bash
# 1. bubble appears at top-centre, drag it, let it snap to an edge
adb shell am start -n com.impel.touchlock/.SettingsActivity
adb shell input keyevent KEYCODE_HOME
adb shell dumpsys window windows | grep -E "ty=APPLICATION_OVERLAY"
#   -> (474,126)(131x131) ... fl=NOT_FOCUSABLE LAYOUT_IN_SCREEN LAYOUT_NO_LIMITS

# 2. tap the pill -> full-screen touch lock appears
adb shell input tap 540 191
adb shell dumpsys window windows | grep -E "ty=APPLICATION_OVERLAY"
#   -> (0,0)(fillxfill) ... WATCH_OUTSIDE_TOUCH     (no NOT_TOUCH_MODAL)

# 3. tap anywhere -> the pill comes back expanded, "Hold to unlock"
adb shell input tap 540 1200
adb exec-out screencap -p > hold.png

# 4. hold 1.2 s -> unlock
adb shell input swipe 540 191 540 191 1400

# 5. hold 0.4 s -> bottom sheet; tap "5m" -> countdown capsule
adb shell input swipe 540 191 540 191 500
#   (the 5m pill is the first amber pill in the sheet)

# 6. black dim: hold the pill, tap "Black dim"; screen goes black, pill is 100 %
adb shell dumpsys window windows | grep sbrt
#   -> ... sbrt=0.0        (or sbrt=0.01 after the self-correction)
adb shell input tap 540 1200      # the pill appears fully opaque
```

Also verified: the pill hides after the 5 s peek and returns on the next tap; the pill position
survives `am force-stop`; `START_STICKY` restores the pill after the process is killed; the
settings preview follows the size slider; and the release APK (R8 + resource shrinking) renders
every state.

---

## 6. Performance and battery

Measured on the API 35 emulator, bubble running:

| Metric | Value |
|---|---|
| Release APK | **158,193 bytes** (≈ 154 KB, signed v1+v2+v3) |
| Debug APK (unminified) | ≈ 1.1 MB |
| Steady-state PSS — service only | **≈ 29 MB** on the emulator (Java heap ≈ 3.4 MB; the rest is the platform/graphics baseline and the three bundled fonts) |
| Steady-state PSS — with the settings screen warm | ≈ 30 MB |
| App-held wakelocks | **0** |
| Work executed over a 4-minute idle window | **none** — no ticker, no alarm, no receiver |
| Wake-up alarms while idle | **0** (only the alarm you explicitly set for the sleep timer) |
| CPU time for a whole session of pill + lock + dim + a fired timer | ≈ 1.5 s |

The APK grew from ~58 KB to ~154 KB almost entirely because of the three bundled typefaces; the
code itself is still a handful of framework views. The one-second countdown repaint is the only
periodic work in the app, and it is started and stopped with the pill's visibility.

---

## 7. API-level notes (Android 8 → 15)

`minSdk 26`, `targetSdk 35`, `compileSdk 35`.

| Level | Behaviour / handling |
|---|---|
| **8.0 / 8.1 (26–27)** | Minimum supported. `TYPE_APPLICATION_OVERLAY`, `startForegroundService`, adaptive icons and `Resources.getFont` are all baseline here. `ACTION_SCREEN_OFF` is already forbidden in the manifest — the receiver is registered at runtime. |
| **9 (28)** | `GLOBAL_ACTION_LOCK_SCREEN` becomes available, so the accessibility lock method works; below that the app silently falls back to device admin. |
| **10 (29)** | Background activity starts from a service are restricted — the sheet's *Settings* item still works because an app holding `SYSTEM_ALERT_WINDOW` is exempt. |
| **11 (30)** | `WindowManager.currentWindowMetrics` / `WindowInsets.Type.systemBars()` are used for the real display size and the insets. |
| **12 (31)** | Modern **untrusted-touch** rules: touches that would pass *through* another app's overlay are blocked. The pill only ever covers its own capsule and consumes only its own touches. |
| **13 (33)** | `POST_NOTIFICATIONS` is a runtime permission; without it the service still runs but the ongoing notification is hidden. Sideloaded accessibility needs *Allow restricted settings* (or install with `-i com.android.vending`). |
| **14 (34)** | Foreground services must declare a type: `specialUse` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`. |
| **15 (35)** | Edge-to-edge is enforced; the settings screen handles `WindowInsets` itself (status/navigation/IME) and clips the scrolling content at the bars. The exact build everything was tested on. |

---

## 8. Known platform limits (handled, not hidden)

* **The power button can never be blocked** by an overlay; neither can the notification shade or
  the system's own gesture handles. While locked, the status bar and navigation bar still belong to
  the system — this is expected and documented, not a bug.
* **Secure windows** (banking apps, DRM video, some system dialogs) hide overlays. Every
  `WindowManager` call is wrapped so the app degrades instead of crashing: the pill simply is not
  drawn there.
* **Waking the pill on any touch while unlocked needs the accessibility service.** The lock and dim
  windows are full-screen and catch their own taps, so the reveal works there without it; with a
  timer but no accessibility, the pill stays visible instead of hiding (see §3.1). It never reads
  window content.
* **`screenBrightness = 0f` means "screen off"** on most panels, and the app self-corrects to
  1 % the first time it happens (§3.4). Untick the checkbox to skip the experiment entirely.
* **Aggressive OEM battery killers** (Xiaomi, Oppo, Vivo, Samsung) can still stop the service.
  The settings screen links straight to the battery-optimisation list and asks for "No restrictions".
* **`setAndAllowWhileIdle` is inexact** — in deep doze the backstop alarm can be deferred by the
  platform (measured: ~30 s late on an idle emulator). The in-process Handler covers the normal
  case exactly; the alarm only exists for the killed-process case.
* Restoring the *locked* state after a process restart is deliberately not done, so a crash or a
  bad state can never leave the screen permanently locked.

---

## 9. Design constraints honoured

* Kotlin, native Android, `android.view` views built in code for the pill and every overlay;
  the settings screen is also built in code from the `Design` tokens — there is no layout XML.
* **No third-party libraries in the app** — no Hilt, Room, Retrofit, Glide, no AndroidX, no
  Material, no Compose. The only dependency is a board-approved, **test-only** exception:
  `testImplementation("junit:junit:4.13.2")`, used by `:app:testDebugUnitTest` and never packaged
  into the APK. Runtime `dependencies { }` is otherwise empty.
* `minSdk 26`, `targetSdk 35`, R8 + resource shrinking on release, VectorDrawable/Canvas icons
  only, no bitmap assets anywhere.
* One foreground service, everything on the main looper, event-driven only: no polling, no
  wakelocks, no per-second background work, no animations while idle.
* One accent colour, one radius language, one type system — the same tokens drive the pill, the
  sheet and the app.

### Fonts

The design uses **Cabinet Grotesk** (Indian Type Foundry) for display/UI and **Instrument Sans**
(Rodrigo Fuenzalida) for body copy, copied from the reference clone's `res/font/`. They are
bundled as static `.ttf` files, not pulled from the network. If you publish this app, check the
licences for those two families (or swap in an open alternative) before shipping.

### Design credit

The visual language — black canvas, amber pills, cream type, bottom sheet — is taken from the
clean-room BrainPal clone in `testing/rca/brainpal-clone`. Impel Down keeps its own behaviour and
copy; only the surface is shared.
