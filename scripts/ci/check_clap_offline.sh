#!/usr/bin/env bash
# Run only on the temporary CI emulator, before the first app launch.
set -euo pipefail
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings get global airplane_mode_on | grep -q 1
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class digital.anchorstudio.soundprint.ClapOfflineModelTest \
  com.anchorstudios.soundprint.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/offline-test.log"
grep -Fq 'OK (1 test)' "$RUNNER_TEMP/offline-test.log"
