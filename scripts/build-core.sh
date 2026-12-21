#!/usr/bin/env bash
# Build the Rust core for Android and regenerate UniFFI Kotlin bindings.
#
# Outputs:
#   app/src/main/jniLibs/arm64-v8a/librcode_ffi.so   (cargo-ndk, release)
#   app/build/generated/uniffi/kotlin/uniffi/rcode_ffi/  (UniFFI Kotlin bindings)
#
# Env:
#   ANDROID_NDK_HOME  NDK root (required by cargo-ndk). Falls back to $ANDROID_HOME/ndk/*.
#   CARGO_NDK_ON_ANDROID=1  Needed only when cargo-ndk itself is built on Termux.
#   PROFILE           release (default) | debug
set -euo pipefail

is_android() {
    if command -v getprop >/dev/null 2>&1 && [ -n "$(getprop ro.build.version.sdk)" ]; then
        return 0
    fi

    if [ -f "/system/build.prop" ]; then
        return 0
    fi

    return 1
}


ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE="$ROOT/core"
APP="$ROOT/app/src/main"
GEN="$ROOT/app/build/generated/uniffi/kotlin"
PROFILE="${PROFILE:-release}"
LIB_NAME="librcode_ffi.so"

# Ensure cargo-installed tools are found (e.g. cargo-ndk).
# export PATH="${CARGO_HOME:-$HOME/.cargo}/bin:$PATH"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -n "$ANDROID_HOME" && -d "$ANDROID_HOME/ndk" ]]; then
        ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME"/ndk/*/ 2>/dev/null | sort -V | tail -n1 | sed 's:/$::')"
        if [[ -z "$ANDROID_NDK_HOME" ]]; then
            ANDROID_NDK_HOME="$ANDROID_HOME/ndk"
        fi
        export ANDROID_NDK_HOME
    fi
fi
: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME is not set and no NDK found under ANDROID_HOME}"

if ! is_android; then
    command -v cargo-ndk >/dev/null || { echo "cargo-ndk not found; please install with: cargo install cargo-ndk --locked" >&2; exit 1; }
fi

PROFILE_FLAG=()
PROFILE_DIR="debug"
if [[ "$PROFILE" == "release" ]]; then
    PROFILE_FLAG=(--release)
    PROFILE_DIR="release"
fi

HOST_LIB="$CORE/target/$PROFILE_DIR/$LIB_NAME"

echo "=> Build so (arm64-v8a, $PROFILE)"
if is_android; then
    (cd "$CORE" && cargo build -p rcode-ffi "${PROFILE_FLAG[@]}")
    mkdir -p "$APP/jniLibs/arm64-v8a/"
    cp "$HOST_LIB" "$APP/jniLibs/arm64-v8a/"
else
    (cd "$CORE" && cargo ndk build -p rcode-ffi -t arm64-v8a -o "$APP/jniLibs" "${PROFILE_FLAG[@]}")
fi

echo "=> Build UniFFI bindgen"
(cd "$CORE" && cargo build --release -p rcode-ffi --features bindgen --bin uniffi-bindgen > /dev/null)

# Generate from the host-built library so metadata matches the Android build.
# (cd "$CORE" && cargo build -p rcode-ffi)

rm -rf "$GEN"
mkdir -p "$GEN"
(cd "$CORE" && "$CORE/target/release/uniffi-bindgen" generate \
    --library "$APP/jniLibs/arm64-v8a/$LIB_NAME" \
    --language kotlin \
    --out-dir "$GEN" \
    --no-format)

echo "==> Done: $GEN"
