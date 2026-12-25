#!/usr/bin/env bash
# Builds rust/ for arm64 Android and puts the library where Gradle packs it.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_NDK:?Set ANDROID_NDK to the NDK folder}"
bash scripts/photocraft.sh
CRAFT_I18N_DIR=${CRAFT_I18N_DIR:-$(bash scripts/translations.sh)}
export CRAFT_I18N_DIR CRAFT_I18N_REQUIRED=1
bin=$(echo "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin)
export CC_aarch64_linux_android="$bin/aarch64-linux-android29-clang"
export CXX_aarch64_linux_android="$bin/aarch64-linux-android29-clang++"
export AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
# 16 KB pages, which newer Android devices use.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
# Identical functions are kept once and relocations packed: a smaller library, the same program.
(cd rust && cargo rustc --release --locked --target aarch64-linux-android --lib -- \
    -C link-arg=-Wl,--icf=all -C link-arg=-Wl,--pack-dyn-relocs=relr -C link-arg=-Wl,-O2)
mkdir -p app/src/main/jniLibs/arm64-v8a
cp rust/target/aarch64-linux-android/release/libfotocraft.so app/src/main/jniLibs/arm64-v8a/
