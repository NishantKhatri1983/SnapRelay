# Snap Relay

Turn the OPPO Snap Key into a timed flashlight switch and a shortcut to Circle to Search, while keeping native screenshots on hold. Snap Relay is a standalone Java app for Android. It needs no root, Shizuku, accessibility service, or network permission.

**Signed release: 0.3.0 · Tested on OPPO Find X9 Pro (CPH2791), ColorOS 17 · Android 14+ required**

**Source on `main`: 0.3.3 (unreleased).** This adds listener recovery and a revised screenshot request. Recovery has been tested in simulation, not yet on a phone. The APK below does not include these changes.

**[Download the signed Android APK](https://github.com/NishantKhatri1983/SnapRelay/releases/download/v0.3.0/SnapRelay-0.3.0.apk)** · [Release notes and SHA-256](https://github.com/NishantKhatri1983/SnapRelay/releases/tag/v0.3.0)

Open the downloaded APK on your phone to install it. You do not need to compile anything. **Physical button detection requires [one-time ADB setup](#enable-button-detection)** on a fresh install.

> This is device-specific software. It relies on a ColorOS key-event log format and requires broad Android log access. Read [Permissions and privacy](#permissions-and-privacy) before installing. Other devices or firmware revisions may not expose the same events.

## Recommended layout

Set **ColorOS Settings → Snap Key → Screenshot**. Then tap each gesture label in Snap Relay to set the middle column. This differs from the fresh-install defaults.

| Physical gesture | Set in Snap Relay | What happens |
| --- | --- | --- |
| Single press | Flashlight | Toggles the rear light. It switches off automatically after 15 seconds by default. |
| Double press | Circle to Search | Requests search on the current screen while unlocked. No notification tap. |
| Hold for about a second | Do nothing | ColorOS takes a native screenshot. |

**Why “Do nothing”?** Snap Relay observes the key; it does not cancel the system action. Leaving hold unassigned in the app prevents a second action. The scissors badge and “Hold to take screenshot” reminder on short presses are ColorOS hints, not confirmation of a capture.

To let Snap Relay handle all three gestures instead, set the ColorOS action to **Nothing**. The app’s separate Screenshot action requires Android consent for each capture. Version 0.3.0 uses a notification tap when triggered from the background. The 0.3.3 source requests the entire display, including visible notifications and floating windows. With **Display over other apps** access it tries to open the consent dialog directly; without that access it uses a notification when in the background. It saves a PNG to `Pictures/SnapRelay`. Protected content may be blank.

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

## Listener recovery (0.3.3 source only)

- After you start listening, Android may restart the service if the system kills its process. A restart is not guaranteed, and Android may require fresh log consent.
- If the reader exits unexpectedly, Snap Relay retries after 3, 15 and 60 seconds. It does not poll for key presses or wake the phone for retries. Explicit access errors stop retries.
- If presses are ignored, tap **Reconnect** in the listener notification and respond to any Android log-access prompt. A quiet reader is not proof that log access is working. Test on the Home screen.
- **Stop listening** cancels retries. After a reboot, force-stop or update, start listening manually. This version adds no boot receiver or new permissions.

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
