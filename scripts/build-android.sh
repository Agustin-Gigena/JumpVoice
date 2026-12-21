#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

export ANDROID_HOME="${ANDROID_HOME:-/hdd/Linux/agigena/Android/Sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
if [ ! -f "$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" ]; then
  echo "Android NDK not found at $ANDROID_NDK_HOME" >&2
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ]; then
  for candidate in /hdd/Linux/agigena/tools/jdk-17*; do
    if [ -x "$candidate/bin/javac" ]; then
      export JAVA_HOME="$candidate"
      export PATH="$JAVA_HOME/bin:$PATH"
      break
    fi
  done
fi

GRADLE="${GRADLE:-$ROOT/android/gradlew}"
if [ ! -x "$GRADLE" ]; then
  for candidate in /hdd/Linux/agigena/tools/gradle-8.11.1/bin/gradle "$(command -v gradle 2>/dev/null || true)"; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then
      GRADLE="$candidate"
      break
    fi
  done
fi

mkdir -p android/app/src/main/jniLibs

echo "[1/3] Building Rust native libraries for Android"
 cargo ndk -P 29 -t arm64-v8a -t x86_64 \
   -o android/app/src/main/jniLibs \
   build -p jumpvoice-bindings --release

echo "[2/3] Generating Kotlin bindings"
cargo run -p jumpvoice-bindings --bin uniffi-bindgen -- generate \
  --library target/aarch64-linux-android/release/libjumpvoice_bindings.so \
  --language kotlin \
  --out-dir android/app/src/main/java \
  --no-format

echo "[3/3] Building debug APK"
cd android
"$GRADLE" :app:assembleGithubDebug

echo "APK: $ROOT/android/app/build/outputs/apk/github/debug/app-github-debug.apk"
