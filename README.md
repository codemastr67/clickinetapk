# Clickinet — Android port

A native Android build of the Clickinet macro recorder/player, using a
floating overlay to capture taps/drags and an Accessibility Service to
replay them — the closest Android equivalent to what the Windows
(SendInput), Linux (XTest), and macOS (CGEvent) builds do, without
requiring root.

Reads and writes the exact same `.cnet` file format as the other three
ports (8-byte little-endian event count + 20-byte packed records), so
macro files are interchangeable across all four platforms.

## How it differs from the desktop ports (important)

Android's security model doesn't allow an app to freely watch or inject
input system-wide the way desktop OSes do, so this port works
differently under the hood:

- **Recording**: tapping "Start Recording" shows a small floating
  control bubble plus a full-screen invisible touch-capture layer over
  whatever app you're using. It logs every tap/drag as it happens, then
  immediately replays it via the Accessibility Service so your
  interaction still reaches the app underneath — with a small (tens of
  milliseconds) replay delay rather than true real-time pass-through.
  This is the most novel/least-tested part of this port — see
  **Known limitations** below.
- **Playback**: no overlay needed. Recorded press → drag → release
  sequences are grouped into gestures and replayed with
  `AccessibilityService.dispatchGesture()`.
- **Save/Load**: uses the Storage Access Framework (system file picker)
  instead of raw file paths, so no storage permission is needed on any
  Android version.

Two one-time permissions are required, both granted from within the app
via the buttons on the main screen:

1. **Display over other apps** (`SYSTEM_ALERT_WINDOW`) — for the
   recording overlay.
2. **Accessibility Service** (enabled manually in system Settings,
   since Android doesn't allow an app to enable this for itself) — for
   gesture playback and pass-through.

## Building it

You have three options — pick whichever fits what you have available.

### Option A: GitHub Actions (no local tooling at all)

This is the easiest path if you don't have Android Studio or an SDK set
up anywhere:

1. Push this folder to a GitHub repo.
2. The included workflow (`.github/workflows/build-apk.yml`) runs
   automatically on push, or trigger it manually from the **Actions**
   tab (`workflow_dispatch`).
3. It builds a debug APK on a Linux runner and uploads it as a build
   artifact called `ClickinetAndroid-debug-apk`.
4. Download the artifact zip, unzip it, and you'll have
   `app-debug.apk` — transfer that to your phone (email it to
   yourself, use a cloud drive, `adb push`, etc.).

Debug builds are automatically signed with a generated debug key, so
there's no signing setup needed for this to install and run.

### Option B: Android Studio

1. Open this folder in Android Studio (Hedgehog/2023.1 or newer
   recommended).
2. If prompted about a missing Gradle wrapper, let Android Studio
   generate one (or **File ▸ Sync Project with Gradle Files**).
3. Build ▸ Build Bundle(s)/APK(s) ▸ Build APK(s), or just run it
   directly on a connected device/emulator with the Run button.

### Option C: Command line with Gradle already installed

```bash
cd clickinet-android
gradle wrapper --gradle-version 8.5   # generates gradlew (not included in this zip)
./gradlew assembleDebug
```

The resulting APK lands at `app/build/outputs/apk/debug/app-debug.apk`.

> This project intentionally doesn't ship a pre-built `gradle-wrapper.jar`
> binary, since it has to be fetched from Google/Gradle's servers and
> this port was written in an environment without access to those. Any
> of the three build options above generates it for you automatically.

## Installing the APK on your phone

1. Transfer `app-debug.apk` to your device.
2. Tap it in a file manager. If this is your first time installing an
   app from outside the Play Store, Android will prompt you to allow
   your file manager/browser to "install unknown apps" — allow it, then
   tap the APK again to install.
3. Launch **Clickinet**, grant the two permissions from the buttons on
   the main screen, and you're ready to record.

## Known limitations

- **Touch pass-through during recording is capture-then-replay, not
  true live streaming.** Fast drags/swipes may look slightly less
  smooth when replayed through than the original gesture. If this
  matters for your use case, Android does support true continuous
  pass-through via `GestureDescription.StrokeDescription.continueStroke()`,
  chaining short segments in real time — this port doesn't implement
  that yet, since it adds meaningful complexity and I couldn't verify
  the timing on a real device from this environment.
- **Not tested on a physical device or emulator** — I don't have
  access to Android tooling in this sandbox, so this is unverified
  source, not a confirmed-working build. Please treat the first run as
  a shakeout: check the in-app log for errors, and file/fix anything
  that comes up.
- Multi-finger/multi-touch gestures aren't recorded — only single-
  pointer taps and drags, matching the single-button-mouse model of
  the desktop ports.
- Some OEM Android skins (e.g. MIUI, some Samsung/One UI versions)
  apply extra restrictions to overlay windows and background services;
  if the bubble doesn't appear, check for an OEM-specific "autostart"
  or "background overlay" toggle for the app in addition to the two
  standard permissions above.

## Project layout

```
clickinet-android/
├── app/src/main/java/com/clickinet/macrotool/
│   ├── InputEvent.kt                  # .cnet record model + byte (de)serialization
│   ├── MacroManager.kt                # recording buffer, save/load, playback orchestration
│   ├── MacroAccessibilityService.kt   # dispatchGesture-based playback/pass-through
│   ├── OverlayService.kt              # floating bubble + full-screen capture layer
│   └── MainActivity.kt                # UI, permissions, Storage Access Framework I/O
├── app/src/main/res/                  # layout, strings, accessibility service config, icon
├── app/src/main/AndroidManifest.xml
├── .github/workflows/build-apk.yml    # CI build producing a downloadable APK
├── build.gradle.kts / settings.gradle.kts / app/build.gradle.kts
└── README.md
```
