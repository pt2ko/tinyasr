# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## What's new in v3.4

- **Streaming constant-memory decoding** — `Transcriber` streams WAV (8/16/24/32-bit PCM & float) and `MediaCodec` audio (`m4a`, `mp3`, `ogg`, `flac`, `opus`) directly into the native engine in 4-second blocks. Peak heap memory drops from hundreds of MB to ~2 MB even on 30-minute recordings, preventing OOM crashes and GC freezes while overlapping decode and inference.
- **More accurate & tunable upstream engine** — builds upstream `dkaraush/tinyasr` (`main`, v10+) with `-O3` JNI bridge, smart prime + performance core pinning (`cpu_capacity >= 65%`, leaving little cores free for smooth 120 Hz UI), selectable **Decoding mode** (`Fast` greedy, `Balanced` beam 4, `Accurate` beam 8), and live **CPU threads** (`Auto`, `2`, `4`, `6`) applied immediately without reloading the model.
- **Live cancellation & real-time speed stats** — cancel long file transcriptions cleanly between chunks, watch words stream in as decoding progresses, and see exact audio duration and real-time speedup (e.g. `28.4× RT`).
- **Flagship AMOLED Studio redesign** — top-lit obsidian glass cards on pure `#000000`, sapphire/coral/emerald studio action tiles with springy press feedback, a custom 120 Hz symmetric `WaveformView` reacting to real mic RMS levels in both **Record** and **Live** modes, and sleek segmented engine controls.
- **One-by-one model management** — tap **Manage** to inspect storage and delete any single language pack or companion file individually with confirmation. No bulk "Remove all" button.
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
