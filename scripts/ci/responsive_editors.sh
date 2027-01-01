#!/usr/bin/env bash
set -euo pipefail
# Dedicated, disposable API 34 runner. Restart instrumentation after every configuration change.
trap 'adb shell wm size reset; adb shell wm density reset; adb shell settings put system font_scale 1.0' EXIT
adb shell wm density 320
failed=0
for profile in 640x1200:2.0 800x1600:1.3 1280x720:1.5 1440x1920:1.0; do
  echo "Editor layout at $profile (320 dpi)"
  adb shell wm size "${profile%:*}"
  adb shell settings put system font_scale "${profile#*:}"
  sleep 2
  adb shell am instrument -w -e class digital.anchorstudio.soundprint.ResponsiveEditorDeviceTest \
    com.anchorstudios.soundprint.test/androidx.test.runner.AndroidJUnitRunner | tee responsive.log
  grep -Fq 'OK (2 tests)' responsive.log || failed=1
done
exit "$failed"
