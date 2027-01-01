#!/usr/bin/env bash
set -euo pipefail
adb shell am instrument -w -e class digital.anchorstudio.soundprint.ScanSamplingDeviceTest \
  com.anchorstudios.soundprint.test/androidx.test.runner.AndroidJUnitRunner | tee scan-sampling.log
grep -Fq 'OK (1 test)' scan-sampling.log
