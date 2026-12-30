#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../../.." && pwd)"
output=${1:?JNI output directory required}
cache=${2:?Rust output directory required}
ndk=${3:?NDK directory required}
grep -Eq '^Pkg.Revision *= *27\.2\.12479018[[:space:]]*$' "$ndk/source.properties"
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  *) echo 'Use Linux or WSL2 with the Linux Android SDK.' >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android28-clang"
test -x "$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
cargo +1.99.0 build --offline --locked --manifest-path "$root/Cargo.toml" \
  --release -p unoone-android-vault-jni --target aarch64-linux-android --target-dir "$cache" -j 1
install -D -m 755 "$cache/aarch64-linux-android/release/libunoone_android_vault_jni.so" \
  "$output/arm64-v8a/libunoone_android_vault_jni.so"
