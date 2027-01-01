#!/bin/sh
# Builds the engine for Android and puts it where the app takes it from.
# Needs ANDROID_NDK_HOME, the Android rustup targets and cargo-ndk.
# ABIS picks the kinds of processor. FEATURES leaves protocols out: RDP waits for its place in the app.
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
out=$here/android/src/main/jniLibs
targets=$(for abi in ${ABIS:-arm64-v8a x86_64}; do printf ' -t %s' "$abi"; done)
rm -rf "$out" && mkdir -p "$out"
cd "$here/rust"
# shellcheck disable=SC2086 # one word for each processor
RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 ${EXTRA_RUSTFLAGS:-}" cargo ndk $targets -P 24 \
  -o "$out" build --release --locked --lib --no-default-features --features "${FEATURES:-telnet,vnc}"
ls -l "$out"/*/
