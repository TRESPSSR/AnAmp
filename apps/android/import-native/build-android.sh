#!/usr/bin/env bash
set -euo pipefail

ndk=${1:?Pass the Android NDK directory}
out=${2:?Pass the output directory}
export CARGO_TARGET_DIR=${3:?Pass the Cargo build directory}
case "$(uname -s)" in
    Darwin) host=darwin-x86_64 ;;
    Linux) host=linux-x86_64 ;;
    *) echo "Build the import bridge on macOS or Linux." >&2; exit 1 ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$host/bin"
cd "$(dirname "$0")"

for spec in 'aarch64-linux-android:arm64-v8a:aarch64-linux-android26-clang'             'x86_64-linux-android:x86_64:x86_64-linux-android26-clang'; do
    IFS=: read -r target abi compiler <<< "$spec"
    clang="$toolchain/$compiler"
    linker="CARGO_TARGET_$(echo "$target" | tr '[:lower:]-' '[:upper:]_')_LINKER"
    env "$linker=$clang" cargo build --release --locked --target "$target"
    mkdir -p "$out/$abi"
    "$clang" -shared -Wl,-z,max-page-size=16384 -Wl,--gc-sections -fvisibility=hidden -Os \
        bridge/amp_jni.c "$CARGO_TARGET_DIR/$target/release/libamp_import.a" \
        -ldl -lm -llog -o "$out/$abi/libamp_import.so"
    "$toolchain/llvm-strip" "$out/$abi/libamp_import.so"
done
