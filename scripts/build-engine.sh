#!/usr/bin/env bash
# Builds upstream tinyasr (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later)
# for Android arm64-v8a and stages both libtinyasr.a and the matching tinyasr.h
# (plus optional tinylid.h if shipped) for Gradle/CMake.
#
# Upstream main provides the latest quantized INT4 Zipformer2 & Zapformer (arch=1)
# engines with hand-tuned ARM NEON / dotprod / i8mm runtime dispatch, Silero VAD
# v5/v6, beam search second-pass decoding, and TZF1-TZF7+ packs including Bengali
# (gu-bn-pa-si-or-as.tzf.gz), English, Arabic, and 70+ languages.
#
# Needs: git, rustup, cargo.
set -euo pipefail

REPO_URL="${TINYASR_REPO_URL:-https://github.com/dkaraush/tinyasr.git}"
REF="${TINYASR_REF:-main}"

root="$(cd "$(dirname "$0")/.." && pwd)"
src="$root/build/tinyasr-upstream"
out="$root/app/src/main/cpp/prebuilt/arm64-v8a"

mkdir -p "$root/build"

if [ ! -d "$src/.git" ]; then
    rm -rf "$src"
    git clone --depth 1 --branch "$REF" "$REPO_URL" "$src"
else
    git -C "$src" fetch --depth 1 origin "$REF"
    git -C "$src" checkout -fq FETCH_HEAD
fi

rustup target add aarch64-linux-android

# Build with maximum release optimization (upstream Cargo.toml uses opt-level=3,
# thin LTO, codegen-units=1, panic=abort) and dynamic ARM64 SIMD dispatch
# (NEON / dotprod / i8mm detected safely at runtime).
cargo build \
    --manifest-path "$src/Cargo.toml" \
    --release \
    --features c-api \
    --target aarch64-linux-android

# Verify required C API symbols exist in the upstream header before staging.
hdr="$src/include/tinyasr.h"
for sym in tinyasr_version tinyasr_load_file tinyasr_set_threads tinyasr_session_new tinyasr_file_new; do
    if ! grep -q "$sym" "$hdr"; then
        echo "ERROR: upstream tinyasr.h is missing required symbol '$sym'" >&2
        exit 1
    fi
done

mkdir -p "$out"
cp "$src/target/aarch64-linux-android/release/libtinyasr.a" "$out/libtinyasr.a"
cp "$hdr" "$out/tinyasr.h"

commit="$(git -C "$src" rev-parse --short HEAD)"
size="$(du -h "$out/libtinyasr.a" | cut -f1)"
echo "tinyasr ready: $out/libtinyasr.a ($size) + tinyasr.h (upstream commit $commit)"
