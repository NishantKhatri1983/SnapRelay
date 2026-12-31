# Snap Relay

Turn the OPPO Snap Key into a timed flashlight switch and a shortcut to Circle to Search, while keeping native screenshots on hold. Snap Relay is a standalone Java app for Android. It needs no root, Shizuku, accessibility service, or network permission.

**Signed release: 0.3.5 · Tested on OPPO Find X9 Pro (CPH2791), ColorOS 17 · Android 14+ required**

**[Download the signed Android APK (v0.3.5)](https://github.com/NishantKhatri1983/SnapRelay/releases/download/v0.3.5/SnapRelay-0.3.5.apk)** · [Release notes and SHA-256](https://github.com/NishantKhatri1983/SnapRelay/releases/tag/v0.3.5)

Open the downloaded APK on your phone to install or update it in place over `0.3.0` / `0.3.4`. You do not need to compile anything. **Physical button detection requires either [Dev Mode Tiles](#dev-mode-tiles-integration-optional) on Wi-Fi or [one-time ADB setup](#enable-button-detection)** on a fresh install.

> This is device-specific software. It relies on a ColorOS key-event log format and requires broad Android log access. Read [Permissions and privacy](#permissions-and-privacy) before installing. Other devices or firmware revisions may not expose the same events.

## Recommended layout (no side popup)

Set **ColorOS Settings → Snap Key → Nothing**. Snap Relay 0.3.4 uses these fresh-install defaults:

| Physical gesture | Default in Snap Relay | What happens |
| --- | --- | --- |
| Single press | Flashlight | Toggles the rear light. It switches off automatically after 15 seconds by default. |
| Double press | Circle to Search | Requests search on the current screen while unlocked. No notification tap. |
| Hold for about a second | Do nothing | Leaves hold unassigned so ColorOS shows no side popup. Use ColorOS **3-finger swipe** for native screenshots (zero popup, zero banking-app impact). |

**Prefer native hold-to-screenshot instead?** Set **ColorOS Settings → Snap Key → Screenshot** and leave Hold & release on **Do nothing**. Snap Relay observes the key; it does not cancel the system action. Note that while ColorOS owns Screenshot, ColorOS draws a scissors badge and “Hold to take screenshot” reminder on short presses that non-root apps cannot hide.

To trigger Snap Relay's separate Screenshot action from Hold & release (with ColorOS set to **Nothing**), assign **Screenshot** in the app. Android requires consent for each capture (`MediaProjection`), requesting the entire display including visible notifications and floating windows. With **Display over other apps** access it tries to open the consent dialog directly; without that access it uses a notification when in the background. It saves a PNG to `Pictures/SnapRelay`. Protected content may be blank.

## Flashlight controls

Use the sliders or **− / +** buttons below the gesture list. Settings save automatically.

- **Brightness:** hardware levels reported by Android, not simulated percentages. The tested device offers four levels and defaults to 2.
- **Auto-off:** 1–60 seconds in one-second steps. **0 disables activation** rather than leaving the light on indefinitely.
- Press again to turn the light off early. A countdown shows the remaining time in the app. Only the flashlight can be triggered by Snap Relay while locked.

## Enable button detection

After installing, review [Permissions and privacy](#permissions-and-privacy). If you trust this build, connect your phone to a trusted computer with [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools). With `adb` on your PATH and only your own phone connected and authorized, run:

```shell
adb devices
adb shell pm grant local.snaprelay android.permission.READ_LOGS
```

Open Snap Relay, configure the gesture labels, and tap **Start listening**. Allow notifications and respond to Android's log-access prompt while the app is visible. The computer is not required during use. Turn off debugging when finished.

## Listener recovery (0.3.4 source)

- After you start listening, Android may restart the service (`START_STICKY`) if the system kills its process. A `BootReceiver` also resumes a wanted session after reboot or app update (falling back to a tap-to-resume notification if the OS blocks background start).
- Each reader first probes log access using only the header PID column (no other app's log text is inspected or stored) to catch Android's silent self-only restriction (`Needs approval`), then immediately attaches the strict `uid=1000` key-tag filter.
- Transient stream closures or `logd` EOFs retry with capped exponential backoff (`2 s`, `5 s`, `15 s`, `30 s`, `60 s`, `2 min`, `5 min`) instead of stopping permanently after 3 attempts. Backoff resets after 60 s of verified access, even with no key presses.
- If Android silently restricts access to Snap Relay's own logs or blocks permission, retries pause cleanly, `WANTED` stays set, and a notification prompts you to tap **Reconnect**. Opening Snap Relay also auto-resumes a stopped wanted session.
- **Stop listening** cancels retries and clears `WANTED` so the listener stays off until you start it again.
- Use the **Background reliability** card to exempt Snap Relay from ColorOS battery optimization and lock it in Recents.

## Dev Mode Tiles integration (optional)

If **Dev Mode Tiles (`com.nishant.devmode` v2.4+)** is installed and paired on the same phone, Snap Relay `0.3.5` automatically verifies its certificate (`31b11be948fdf9af7e948c43fe4e04314ecba823c4546872583aeb85c65da8ec`) and binds to `com.nishant.devmode.SnapRelayBridge` (no Shizuku, no Accessibility Service, no extra permissions):

- **Auto-listen without the log-access prompt:** runs the fixed `uid=1000` key-event filter as `shell` (`:snapstream`) while Wireless Debugging is on over Wi-Fi, bypassing Android 17's `LogcatManagerService` consent dialog. Reconnects automatically when Wi-Fi returns.
- **Silent native screenshots:** sends fixed message `201` (`input keyboard -d 0 keyevent 120`) for a native ColorOS screenshot with **no** right-side popup (with ColorOS Snap Key set to `Nothing`) and **no** `MediaProjection` consent dialog.
- Opt-in toggles live in **Dev Mode Tiles → App bridge → Snap Relay** (all off by default). You can disable the bridge or switch to local `READ_LOGS` anytime in Snap Relay.

## About the ColorOS “Hold to take screenshot” side popup

- While **ColorOS Settings → Snap Key** is set to **Screenshot**, ColorOS itself draws the scissors badge and “Hold to take screenshot” reminder on short presses. Non-root apps cannot intercept the key before ColorOS or hide that SystemUI hint window.
- To remove that popup completely, set **ColorOS Settings → Snap Key → Nothing**. Then either use ColorOS's 3-finger swipe gesture for native screenshots or assign Snap Relay's consent-based Screenshot action (note: Android 14+ requires approval per capture unless using Shizuku or an AccessibilityService, which Snap Relay intentionally avoids to stay compatible with banking apps).

## Build from source (optional)

On Windows use PowerShell 7, JDK 17, Android SDK Platform 36, Build Tools 36.0.0 and Platform Tools. Set `JAVA_HOME` and `ANDROID_HOME` to their installation directories.

```powershell
git clone https://github.com/NishantKhatri1983/SnapRelay.git
cd SnapRelay
./build.ps1
```

The script runs gesture, timer and recovery tests, compiles Java, packages the app, signs it locally, verifies its signature and lists its permissions. No Gradle or external app dependencies are needed. **Keep `out/local.p12` and `out/local.pass` private and backed up together.** The script generates them on the first build. A different key cannot update an existing installation in place.

To install your own build instead of the release APK, connect one authorized phone and run:

```powershell
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
& $adb devices
& $adb install -r ./out/SnapRelay.apk
```

Then follow [Enable button detection](#enable-button-detection).

## Permissions and privacy

| Access | Purpose and limits |
| --- | --- |
| `READ_LOGS` | A broad development permission that can expose sensitive logs. The [listener](src/Listener.java) filters `logcat` by system UID, tags and event text. It does not persist raw log history. Only grant this to a build you trust. |
| Notifications and foreground services | Keep the user-started listener visible with a Stop control. A separate media-projection service runs only for the app’s consent-based screenshot action. |
| Display over other apps | Optional, powerful permission allowing overlays. Android may block background search without it. Snap Relay uses the background activity launch exception and does not draw a floating window. |
| `WAKE_LOCK` | Keeps the CPU, not the display, awake for a timed flashlight activation. The lock has a timeout of the selected duration plus five seconds and is released on shutoff. |

Snap Relay has no internet permission. Circle to Search is provided by the phone's search provider, which has its own data practices. App compatibility, including with banking apps, is not guaranteed. Avoid testing search or screenshots on sensitive screens.

To stop the reader, use **Stop listening**. To remove log access, run `adb shell pm revoke local.snaprelay android.permission.READ_LOGS`. Optional overlay access can be revoked in Android settings. Uninstalling does not delete saved images or change the native Snap Key assignment.

## Troubleshooting

- **Try works but the button does not:** restart listening with the app visible after a reboot, update or process termination. Check whether the named-record count increases. Generic markers alone do not trigger gestures.
- **Search only works while the app is open:** check **Direct search** in the app. If you accept the tradeoff, allow Display over other apps for Snap Relay and test again after leaving it in the background. The contextual search API is firmware-dependent.
- **Timing:** a single press waits 350 ms for a second press. An app-managed hold is recognized on release after at least 650 ms. The native hold threshold is controlled by ColorOS.

## Technical references

Snap Relay is an independent implementation, not a fork or an official OPPO or Google product. The projects below informed the investigation of the device and Android APIs:

- [SnapKey Map](https://github.com/heykay-47/SnapKeyMap) — OPPO key-event log signatures and device behavior.
- [SnapKey Mapper](https://github.com/Damien-llado/snapkey-mapper) — release-event timing ([notice](notices/snapkey-mapper.txt)).
- [SnapMapper](https://github.com/amarsakore/SnapMapper) — foreground contextual search technique ([notice](notices/SnapMapper.txt)).
- Android documentation: [background activity launches](https://developer.android.com/guide/components/activities/secure-bal), [MediaProjection](https://developer.android.com/media/grow/media-projection) and [CameraManager](https://developer.android.com/reference/android/hardware/camera2/CameraManager).

The notices apply to the referenced projects, not to Snap Relay as a whole.
