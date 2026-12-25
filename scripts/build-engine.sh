#!/usr/bin/env bash
# Builds rust/ for arm64 Android and puts the library where Gradle packs it.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_NDK:?Set ANDROID_NDK to the NDK folder}"
bin=$(echo "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin)
export CC_aarch64_linux_android="$bin/aarch64-linux-android29-clang"
export CXX_aarch64_linux_android="$bin/aarch64-linux-android29-clang++"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
# 16 KB pages, which newer Android devices use.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
(cd rust && cargo build --release --locked --target aarch64-linux-android)
mkdir -p app/src/main/jniLibs/arm64-v8a
cp rust/target/aarch64-linux-android/release/libfotocarft.so app/src/main/jniLibs/arm64-v8a/
