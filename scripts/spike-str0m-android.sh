#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

cargo ndk -t arm64-v8a build --release -p jumpvoice-core --example str0m_spike
adb ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} push \
  target/aarch64-linux-android/release/examples/str0m_spike /data/local/tmp/str0m_spike
adb ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} shell chmod +x /data/local/tmp/str0m_spike
adb ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} shell /data/local/tmp/str0m_spike --self-test
