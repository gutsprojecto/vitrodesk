#!/bin/sh
# Regenerates the committed Kotlin bindings from the Rust core.
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
target=${CARGO_TARGET_DIR:-$here/rust/target}
(cd "$here/rust" && cargo build --locked --lib)
tmp=$(mktemp -d)
(cd "$here/bindgen" && cargo run -q --release -- generate --library "$target/debug/libtermix_ssh_core.so" --language kotlin --no-format --out-dir "$tmp")
rm -rf "$here/android/src/main/java/uniffi"
cp -r "$tmp/uniffi" "$here/android/src/main/java/"
rm -rf "$tmp"
