#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

SCENARIO="wi-fi-direct"
SOAK_MINUTES="30"
SERIALS=""
DRY_RUN="0"
TRIGGER_MAP="${JV_TRIGGER_MAP:-}"
TEST_INVITE="jv1.EREREREREREREREREREREQ.IiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiIiI"
RUNNER="com.agustingigena.jumpvoice.test/androidx.test.runner.AndroidJUnitRunner"
PKG="com.agustingigena.jumpvoice"

usage() {
  cat <<'EOF'
Usage: scripts/device-lab/run-device-lab.sh [options]
  --scenario <wi-fi-direct|ble|autostart-notification|autostart-handsfree|soak>
  --soak-minutes <N>               default 30
  --serials <s1,s2[,s3[,s4]]>      2-4 physical devices
  --trigger-map "serial=MAC;..."   paired Bluetooth intercom per device (or JV_TRIGGER_MAP)
  --dry-run                        validate options and print commands
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --scenario) SCENARIO="$2"; shift 2 ;;
    --soak-minutes) SOAK_MINUTES="$2"; shift 2 ;;
    --serials) SERIALS="$2"; shift 2 ;;
    --trigger-map) TRIGGER_MAP="$2"; shift 2 ;;
    --dry-run) DRY_RUN="1"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 2 ;;
  esac
done

case "$SCENARIO" in
  wi-fi-direct|ble|autostart-notification|autostart-handsfree|soak) ;;
  *) echo "Unsupported scenario: $SCENARIO" >&2; exit 2 ;;
esac
case "$SOAK_MINUTES" in
  ''|*[!0-9]*) echo "--soak-minutes must be an integer" >&2; exit 2 ;;
esac

if [ -z "$SERIALS" ]; then
  if [ "$DRY_RUN" = "1" ]; then
    SERIALS="SERIAL1,SERIAL2"
  else
    SERIALS="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }' | paste -sd, -)"
  fi
fi
IFS=',' read -r -a DEVICES <<< "$SERIALS"
if [ "${#DEVICES[@]}" -lt 2 ] || [ "${#DEVICES[@]}" -gt 4 ]; then
  echo "JumpVoice v1 device lab requires 2-4 devices, got ${#DEVICES[@]}" >&2
  exit 2
fi

SOAK_SECONDS=$((SOAK_MINUTES * 60))
ARTIFACTS="artifacts/device-lab/$SCENARIO"
TEST_CLASS="com.agustingigena.jumpvoice.device.DeviceLabTransportTest"
case "$SCENARIO" in
  soak) TEST_CLASS="com.agustingigena.jumpvoice.device.DeviceLabSoakTest" ;;
  autostart-*) TEST_CLASS="com.agustingigena.jumpvoice.device.DeviceLabAutoStartTest" ;;
esac

trigger_for() {
  local serial="$1"
  if [ -z "$TRIGGER_MAP" ]; then
    echo ""
    return
  fi
  echo "$TRIGGER_MAP" | tr ';' '\n' | awk -F= -v s="$serial" '$1 == s { print $2; exit }'
}

if [ "$DRY_RUN" = "1" ]; then
  echo "[dry-run] build: bash scripts/build-android.sh"
  echo "[dry-run] build: (cd android && gradle :app:assembleGithubDebugAndroidTest)"
  for index in "${!DEVICES[@]}"; do
    serial="${DEVICES[$index]}"
    trigger="$(trigger_for "$serial")"
    echo "[dry-run] adb -s $serial install -r -t android/app/build/outputs/apk/github/debug/app-github-debug.apk"
    echo "[dry-run] adb -s $serial install -r -t android/app/build/outputs/apk/androidTest/github/debug/app-github-debug-androidTest.apk"
    echo "[dry-run] adb -s $serial shell am instrument -w -e deviceLab true -e class $TEST_CLASS -e scenario $SCENARIO -e invite $TEST_INVITE -e nodeIndex $index -e soakSeconds $SOAK_SECONDS ${trigger:+-e triggerAddress $trigger} $RUNNER"
  done
  exit 0
fi

bash scripts/build-android.sh
(cd android && gradle :app:assembleGithubDebugAndroidTest)

APK_APP="android/app/build/outputs/apk/github/debug/app-github-debug.apk"
APK_TEST="android/app/build/outputs/apk/androidTest/github/debug/app-github-debug-androidTest.apk"
mkdir -p "$ARTIFACTS"
declare -a PIDS=()
declare -a LOGS=()

for index in "${!DEVICES[@]}"; do
  serial="${DEVICES[$index]}"
  trigger="$(trigger_for "$serial")"
  if [ "${SCENARIO#autostart-}" != "$SCENARIO" ] && [ -z "$trigger" ]; then
    echo "Scenario $SCENARIO requires --trigger-map (or JV_TRIGGER_MAP) for $serial" >&2
    exit 2
  fi
  echo "Preparing $serial (node $index)"
  adb -s "$serial" install -r -t "$APK_APP" >/dev/null
  adb -s "$serial" install -r -t "$APK_TEST" >/dev/null
  for permission in \
    android.permission.RECORD_AUDIO \
    android.permission.BLUETOOTH_CONNECT \
    android.permission.BLUETOOTH_SCAN \
    android.permission.BLUETOOTH_ADVERTISE \
    android.permission.NEARBY_WIFI_DEVICES \
    android.permission.ACCESS_FINE_LOCATION \
    android.permission.POST_NOTIFICATIONS; do
    adb -s "$serial" shell pm grant "$PKG" "$permission" >/dev/null 2>&1 || true
  done
  adb -s "$serial" logcat -c || true
  log="$ARTIFACTS/${serial//[:\/]/_}.log"
  LOGS+=("$log")
  args=(shell am instrument -w -e deviceLab true -e class "$TEST_CLASS" -e scenario "$SCENARIO" -e invite "$TEST_INVITE" -e nodeIndex "$index" -e soakSeconds "$SOAK_SECONDS")
  if [ -n "$trigger" ]; then
    args+=(-e triggerAddress "$trigger")
  fi
  (
    adb -s "$serial" "${args[@]}" "$RUNNER" | tee "$log"
  ) &
  PIDS+=("$!")
done

status=0
for pid in "${PIDS[@]}"; do
  if ! wait "$pid"; then status=1; fi
done
for index in "${!DEVICES[@]}"; do
  serial="${DEVICES[$index]}"
  adb -s "$serial" logcat -d > "$ARTIFACTS/${serial//[:\/]/_}-logcat.txt" || true
done
for log in "${LOGS[@]}"; do
  if grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$log"; then status=1; fi
  if ! grep -qE 'OK \([0-9]+ tests?\)' "$log"; then status=1; fi
done
if [ "$status" -ne 0 ]; then
  echo "Device lab scenario $SCENARIO FAILED. See $ARTIFACTS" >&2
  exit 1
fi
echo "Device lab scenario $SCENARIO passed on ${#DEVICES[@]} devices. Logs: $ARTIFACTS"
