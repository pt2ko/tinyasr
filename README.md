# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## What's new in v3.6

- **Real voice-to-text picker & honest setup dialog** — added `SpeechRecognizeActivity` for `android.speech.action.RECOGNIZE_SPEECH`, so apps can open Android's chooser and select **tinyasr → Always** as the default voice-to-text dialog. Tapping **Voice input** now opens a clean status dialog reading the real system `voice_recognition_service` setting, with a one-tap **Test / choose voice-to-text dialog** button and clear One UI 7 path instructions instead of jumping straight into the Digital assistant tab.
- **Proven accuracy & zero-lag speed tuning** — removed aggressive dynamic gain pumping that could raise noise floors and confuse VAD; **DC filter** is now optional and off by default (unaltered linear audio reaches the engine), while the verified Blackman windowed-sinc anti-aliasing resampler remains always on for 44.1 / 48 kHz audio. Switched **Live**, system dictation, and the voice popup to fast greedy decoding (`beam = 0`) while keeping full beam search (`4` / `8`) for File & Record, increased file streaming chunks to `10 s` for fewer JNI round trips, and fixed punctuation spacing in `TinyAsrRecognitionService` (including Bengali `।`).
- **Smooth 120 Hz OLED graphics & motion** — added lightweight `PulseRingsView` radial halo rings around the active logo and voice dialog mic emblem, upgraded `WaveformView` with a cached vertical `LinearGradient` shader and subtle glow halo, added staggered card entrance animations, transcript fade-in on completion, and tactile micro-bounce feedback on Copy / Save / Share.
- **Strict in-place update continuity** — removed the random keystore fallback from `.github/workflows/build.yml` (workflow now fails loudly if both `debug.keystore` and `debug.keystore.base64` are missing and prints the signing `SHA256:`) and raised CI `versionCode` to `1000 + run_number` (`3.6.<run_number>`) so builds always upgrade cleanly in place with all imported models intact.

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
