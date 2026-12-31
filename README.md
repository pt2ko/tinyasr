# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## Features

- **Kotlin codebase on Gradle 9.3.1 + AGP 9.1.1** — clean built-in Kotlin build targeting Android 15 (API 35), ARM64, and 16 KB page sizes.
- **Upstream `dkaraush/tinyasr` v10+ engine** — `scripts/build-engine.sh` compiles the latest upstream Rust engine with full **Zapformer** (`arch=1`) and **Zipformer2** support, covering `TZF1`–`TZF7+` packs including Bengali (`gu-bn-pa-si-or-as.tzf.gz`), English, Arabic, and Silero VAD v5/v6. Uses `tinyasr_load_file()` disk streaming and chunked `tinyasr_file_push()`/`next()`/`finish()` for low RAM usage, with exact JNI error reporting via `nativeLastError()`.
- **One-by-one model management** — tap **Manage** to inspect total storage and delete any single language pack (`*.tzf`) or companion file (`silero_vad.onnx`, `tinylid.bin`, `tinypar.tpar`) individually with confirmation. There is no bulk "Remove all" button.
- **Clutter-free AMOLED pitch-black interface** — 4 streamlined OLED cards (Studio, Transcript, Models, More) with human-readable language labels, **Clear** transcript button, elapsed recording/live timer, pulsing active status dot, smoothed live audio level meter, keep-screen-on during recording/live capture, subtle haptic feedback, and an About dialog.
- **Zero-network privacy** — no `INTERNET` permission inside the app; **Browse HuggingFace models** opens `TelegramMessenger/TinyASR` in your browser.
- **File, Record & Live transcription** — decodes `m4a`, `mp3`, `ogg`, `wav`, `flac` on device with live determinate percentage progress, records 16 kHz mono WAV with recording-state/stall guards, streams real-time live captions without early-stop session leaks, and registers a system `RecognitionService` synced to your active model pack and language.
- **Clean sharing & storage** — properly segmented `FileProvider` share URIs, automatic cleanup of temporary imported cache audio, and 24-hour pruning of exported share files.
- **Smooth in-place updates** — shared signing keystore (`debug.keystore` / `debug.keystore.base64` verified identical), fixed package ID (`dev.tinyasr.app`), and auto-incrementing `versionCode`, preserving all imported models across updates.

## Repository layout

- `app/` — Android 15 Kotlin app (AMOLED pitch-black UI, v10+ JNI bridge, model store, recognition service)
- `scripts/build-engine.sh` — clones and builds upstream `dkaraush/tinyasr` (`main`) for `arm64-v8a` and stages `libtinyasr.a` + `tinyasr.h`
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
