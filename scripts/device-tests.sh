#!/usr/bin/env bash
# Builds the device tests, minified, and runs them on the connected device or emulator. With
# several of them, set ANDROID_SERIAL.
#
# With --production, it also checks that the device can connect to the real server.
set -euo pipefail

cd "$(dirname "$0")/.."
adb="${ANDROID_HOME:?}/platform-tools/adb"
package=io.traffical.devicetests

# Always, so that an old app is never what gets tested.
./gradlew --quiet :device-tests:assembleRelease

"$adb" uninstall "$package" >/dev/null 2>&1 || true
"$adb" install "device-tests/build/outputs/apk/release/device-tests-release.apk" >/dev/null

run() {
  local suite=$1 output id
  id="$1-$RANDOM$RANDOM"
  "$adb" logcat -c
  "$adb" shell am force-stop "$package"
  "$adb" shell am start -n "$package/.DeviceTestActivity" --es suite "$suite" --es run "$id" >/dev/null
  for _ in $(seq 180); do
    sleep 1
    output=$("$adb" logcat -d -s TrafficalTest:V AndroidRuntime:E StrictMode:D)
    if grep -q "$id PASSED" <<<"$output"; then
      echo "ok   $suite"
      return
    fi
    if grep -qE "$id FAILED" <<<"$output"; then break; fi
    if ! "$adb" shell ps -A 2>/dev/null | grep -q "$package" && ! "$adb" shell ps | grep -q "$package"; then
      echo "the app is gone"
      break
    fi
  done
  echo "FAIL $suite"
  tail -n 80 <<<"$output"
  exit 1
}

echo "API $("$adb" shell getprop ro.build.version.sdk)"
run vectors
run parity
run delivery
run main-thread
run before-kill
run after-kill
if [ "${1:-}" = --production ]; then run production; fi
