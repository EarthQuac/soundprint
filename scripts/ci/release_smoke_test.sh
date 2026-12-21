#!/usr/bin/env bash
# Installs the minified, signed release APK on a running emulator, launches it, exercises background work,
# and fails on crashes or reflection errors that only show up in R8-minified builds.
# Usage: release_smoke_test.sh <signed-release.apk> <output-dir>
set -uo pipefail

APK="${1:?usage: release_smoke_test.sh <apk> <output-dir>}"
OUT="${2:?usage: release_smoke_test.sh <apk> <output-dir>}"
PKG="com.anchorstudios.soundprint"
ACTIVITY="digital.anchorstudio.soundprint.MainActivity"
mkdir -p "$OUT"
failures=0
fail() { echo "FAIL: $*"; failures=$((failures + 1)); }

adb wait-for-device
until [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == "1" ]]; do sleep 2; done
adb shell input keyevent 82 || true   # dismiss keyguard

adb logcat -c
echo "== install"
adb install -r -t -g "$APK" || { echo "FAIL: install failed"; exit 1; }

echo "== cold start"
adb shell am start -W -n "$PKG/$ACTIVITY" | tee "$OUT/am_start.txt"
sleep 25
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
[[ -n "$PID" ]] || fail "app process is not running 25s after launch"
adb exec-out screencap -p > "$OUT/after_launch.png" || true

echo "== background and resume"
adb shell input keyevent KEYCODE_HOME
sleep 5
adb shell am start -W -n "$PKG/$ACTIVITY" >/dev/null
sleep 8
[[ -n "$(adb shell pidof "$PKG" | tr -d '\r')" ]] || fail "app process died after background/resume"

echo "== run the app's scheduled WorkManager jobs now"
adb shell dumpsys jobscheduler > "$OUT/jobscheduler.txt" 2>&1 || true
JOB_IDS="$(grep -E "JOB #u[0-9a-z]+/[0-9]+: .* ${PKG}/" "$OUT/jobscheduler.txt" \
  | sed -E 's/.*JOB #u[0-9a-z]+\/([0-9]+):.*/\1/' | sort -un)"
if [[ -z "$JOB_IDS" ]]; then
  echo "note: no scheduled jobs found for $PKG; skipping forced worker run"
else
  for id in $JOB_IDS; do
    echo "running job $id"
    adb shell cmd jobscheduler run -f "$PKG" "$id" || true
  done
  sleep 25
  [[ -n "$(adb shell pidof "$PKG" | tr -d '\r')" ]] || echo "note: process not alive after workers (it may have exited normally)"
fi

adb logcat -d > "$OUT/logcat.txt"
adb exec-out screencap -p > "$OUT/final.png" || true

echo "== scan logcat"
if grep -A4 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG"; then
  fail "fatal exception in $PKG"
  grep -B1 -A25 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -80
fi
if grep -q "ANR in $PKG" "$OUT/logcat.txt"; then
  fail "ANR in $PKG"
fi
# Typical release-only breakages from R8 removing or renaming reflective targets.
if grep -E "ClassNotFoundException|NoSuchMethodException|NoSuchMethodError|NoSuchFieldError|Could not instantiate|IllegalAccessError|VerifyError|Serializer for class" "$OUT/logcat.txt" \
  | grep -Ei "soundprint|anchorstudio|androidx\.work|kotlinx\.serialization|onnx|jaudiotagger" > "$OUT/reflection_errors.txt"; then
  fail "reflection/minification errors in logcat"
  head -40 "$OUT/reflection_errors.txt"
fi

if [[ "$failures" -gt 0 ]]; then
  echo "Smoke test FAILED ($failures problem(s)). See logcat.txt and the screenshots in the artifact."
  exit 1
fi
echo "Smoke test passed."
