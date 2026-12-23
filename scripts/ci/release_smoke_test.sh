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
fail() { echo "FAIL: $*"; failures=$((failures + 1)); annotate error "$*"; }

# GitHub workflow-command annotations: visible in the run summary and readable through the API.
annotate() {
  local level="$1"; shift
  local msg="$*"
  msg="${msg//'%'/'%25'}"; msg="${msg//$'\r'/}"; msg="${msg//$'\n'/'%0A'}"
  echo "::${level} title=Release smoke test::${msg:0:1500}"
}

adb wait-for-device
until [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == "1" ]]; do sleep 2; done
adb shell input keyevent 82 || true   # dismiss keyguard

adb logcat -c
echo "== install"
if ! INSTALL_OUT="$(adb install -r -t "$APK" 2>&1)"; then
  echo "$INSTALL_OUT"
  annotate error "adb install failed: $INSTALL_OUT"
  exit 1
fi
echo "$INSTALL_OUT"

APP_UID="$(adb shell cmd package list packages -U "$PKG" | tr -d '\r' | awk -v app="package:$PKG" '$1 == app { sub(/^uid:/, "", $2); print $2 }')"
[[ "$APP_UID" =~ ^[0-9]+$ ]] || { echo "Could not resolve app uid"; exit 1; }
echo "== cold start"
adb shell am start -W -n "$PKG/$ACTIVITY" | tee "$OUT/am_start.txt"
sleep 25
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
if [[ -z "$PID" ]]; then
  fail "app process is not running 25s after launch. am start said: $(tr '\n' ' ' < "$OUT/am_start.txt" | head -c 300)"
  adb logcat -d -b crash > "$OUT/crash_buffer.txt" 2>&1 || true
  [[ -s "$OUT/crash_buffer.txt" ]] && annotate error "crash buffer: $(grep -v '^---' "$OUT/crash_buffer.txt" | head -25)"
fi
adb exec-out screencap -p > "$OUT/after_launch.png" || true

echo "== background and resume"
adb shell input keyevent KEYCODE_HOME
sleep 5
adb shell am start -W -n "$PKG/$ACTIVITY" >/dev/null
sleep 8
[[ -n "$(adb shell pidof "$PKG" | tr -d '\r')" ]] || fail "app process died after background/resume"

echo "== run the app's scheduled WorkManager jobs now"
adb shell dumpsys jobscheduler > "$OUT/jobscheduler.txt" 2>&1 || fail "Could not list scheduled jobs"
JOB_IDS="$(grep -E "JOB #u[0-9a-z]+/[0-9]+: .*${PKG}/" "$OUT/jobscheduler.txt" \
  | sed -E 's/.*JOB #u[0-9a-z]+\/([0-9]+):.*/\1/' | sort -un)"
if [[ -z "$JOB_IDS" ]]; then
  echo "note: no scheduled jobs found for $PKG; skipping forced worker run"
else
  for id in $JOB_IDS; do
    echo "running job $id"
    adb shell cmd jobscheduler run -f "$PKG" "$id" || fail "Job $id could not run"
  done
  sleep 25
  [[ -n "$(adb shell pidof "$PKG" | tr -d '\r')" ]] || echo "note: process not alive after workers (it may have exited normally)"
fi

# Do not pre-grant notifications. Exercise onboarding, denial, a real import and a cold reopen.
python3 scripts/ci/check_home_import.py "$PKG" "$ACTIVITY" "$OUT" || fail "Home and first import checks failed"

# Match this app across restarts. Unrelated Android workers log reflection failures too.
adb logcat -d --uid="$APP_UID" > "$OUT/logcat.txt" || fail "Could not capture app logs"
adb logcat -d -s ActivityManager:E | grep -F "ANR in $PKG" > "$OUT/anr.txt" || [[ $? = 1 ]] || fail "Could not read ANR logs"
adb exec-out screencap -p > "$OUT/final.png" || true

echo "== scan logcat"
if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt"; then
  fail "fatal exception in $PKG: $(grep -A14 'FATAL EXCEPTION' "$OUT/logcat.txt" | head -16)"
fi
if [[ -s "$OUT/anr.txt" ]] || grep -Fq "ANR in $PKG" "$OUT/logcat.txt"; then
  fail "ANR in $PKG"
fi
# Typical release-only breakages from R8 removing or renaming reflective targets.
if grep -E "ClassNotFoundException|NoSuchMethodException|NoSuchMethodError|NoSuchFieldError|Could not instantiate|IllegalAccessError|VerifyError|Serializer for class" "$OUT/logcat.txt" \
  | grep -Ei "soundprint|anchorstudio|androidx\.work|kotlinx\.serialization|onnx|jaudiotagger" > "$OUT/reflection_errors.txt"; then
  fail "reflection/minification errors in logcat: $(head -8 "$OUT/reflection_errors.txt")"
fi

if [[ "$failures" -gt 0 ]]; then
  echo "Smoke test FAILED ($failures problem(s)). See logcat.txt and the screenshots in the artifact."
  exit 1
fi
annotate notice "passed: launched, survived background/resume, ran $(echo "$JOB_IDS" | wc -w) scheduled job(s), no crashes or reflection errors"
echo "Smoke test passed."
