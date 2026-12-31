# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## What's new in v3.8

- **Field-recorder OLED design** — stripped out neon glows, pulsing aurora orbs, and tinted rainbow tiles in favor of a flat matte black (`#000000` / `#0D0D0F`) instrument layout with crisp `1dp` hairlines, chalk-white primary actions, and a single vermilion Record accent.
- **Purpose-built tactile controls** — replaced generic stacked buttons and static bars with `TapeDeckMeterView` (real-time scrolling waveform tape, calibrated dB ruler, and smooth file scrub bar), `ShutterButtonView` (spring-morphing Record circle / Stop square with hairline pulse), and `SegmentedSwitchView` (single-view sliding-thumb control for Decoding and Threads).
- **Live tabular timer** — shows `MM:SS.d` tenths of a second in monospace tabular numerals during recording and Live sessions.
- **Cleaner, modular Kotlin** — trimmed `MainActivity` from ~1,858 lines down to ~1,470 lines by extracting `Formatters` and `MainDialogs`, removing dead views/drawables, and tightening copy across the UI.
- **Preserves v3.6–v3.7 reliability** — seamless portrait/landscape rotation with zero Activity restart, `RECOGNIZE_SPEECH` popup chooser, honest Voice Input settings dialog, optional DC filter (raw signal default), greedy Live/dictation decoding, one-by-one model deletion, and persistent signing keystore caching in GitHub Actions.

## Repository layout

- `app/` — Android 15 Kotlin app (AMOLED studio UI, v10+ JNI bridge, streaming decoder, model store, recognition service)
- `scripts/build-engine.sh` — clones and builds upstream `dkaraush/tinyasr` (`main`) for `arm64-v8a`, verifies C API symbols, and stages `libtinyasr.a` + `tinyasr.h`
- `third_party/tinyasr/LICENSE` — retained GPL-3.0-or-later license text (see `NOTICE`)
- `scripts/check-layout.sh` — verifies every layout view declares explicit size attributes
- `.github/workflows/build.yml` — Node 24 native GitHub Actions workflow (`checkout@v7`, `setup-java@v6` JDK 21, `setup-gradle@v6` Gradle 9.3.1, `upload-artifact@v7`)

## Build with GitHub Actions

Push to GitHub to run the `build` workflow automatically. It restores the shared signing keystore, builds the native Rust engine (`arm64-v8a`), runs layout checks, bumps `versionCode`, compiles the APK, and uploads `tinyasr-android15-oneui7-arm64-apk` as a workflow artifact.

## Build locally

```bash
# 1. Build the native Rust engine for arm64-v8a
scripts/build-engine.sh

# 2. Verify layouts and build the Android 15 ARM64 APK
scripts/check-layout.sh
./gradlew assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
