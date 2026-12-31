# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## What's new in v3.5

- **Studio Audio DSP for dramatically better accuracy** — `AudioDsp` adds a **Blackman windowed-sinc anti-aliasing resampler** (44.1 / 48 kHz → 16 kHz, preserving sharp consonants like `s`, `sh`, `t`, `k` and Bengali sounds), a single-pole **DC blocker**, gentle quiet-voice **SoftGainNormalizer**, **trailing silence padding** (320 ms files / 240 ms live & dictation) so final words never clip, and smart **punctuation spacing** (including Bengali danda `।`). Toggleable via the **Audio enhance** pill.
- **Zero-drop Live batching & smooth 120 Hz UI** — replaced Live frame dropping with a coalescing batch queue (never drops mid-sentence words, fewer JNI calls), removed ScrollView `animateLayoutChanges` jank, eliminated `Regex` word-count allocations during streaming, paused hidden `WaveformView` ticks, reserved fast-core headroom in Auto thread mode, and tuned worker priority below the UI thread.
- **Streaming constant-memory decoding** — `Transcriber` streams WAV (8/16/24/32-bit PCM & float) and `MediaCodec` audio (`m4a`, `mp3`, `ogg`, `flac`, `opus`) directly into the native engine in 4-second blocks (~2 MB peak heap even on 30-minute recordings), with live cancellation and real-time speedup stats (e.g. `28.4× RT`).
- **Tunable upstream engine** — builds upstream `dkaraush/tinyasr` (`main`, v10+) with `-O3` JNI bridge, prime + performance core pinning, selectable **Decoding mode** (`Fast` greedy, `Balanced` beam 4, `Accurate` beam 8), and live **CPU threads** (`Auto`, `2`, `4`, `6`).
- **Premium AMOLED Studio UI** — pure `#000000` canvas with top-lit obsidian glass cards, ambient sapphire header divider, tinted studio tiles with springy press feedback, recessed 120 Hz `WaveformView` stage, segmented engine controls, and one-by-one model management (no bulk "Remove all" button).
- **Smooth in-place updates** — shared signing keystore (`debug.keystore` / `debug.keystore.base64` verified identical), fixed package ID (`dev.tinyasr.app`), and auto-incrementing `versionCode`, preserving all imported models across updates.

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
