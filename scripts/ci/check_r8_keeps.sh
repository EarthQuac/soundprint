#!/usr/bin/env bash
# Static check: classes that must survive R8 under their original names are present in the release APK.
# These are loaded by name at runtime (WorkManager, JNI, reflection), so a renamed or removed class is a crash
# that only appears in minified release builds.
set -euo pipefail
APK="${1:?usage: check_r8_keeps.sh <apk>}"

ANALYZER="$(command -v apkanalyzer || true)"
[[ -n "$ANALYZER" ]] || ANALYZER="$(find "${ANDROID_HOME:?}/cmdline-tools" -name apkanalyzer -type f 2>/dev/null | head -1)"
[[ -n "$ANALYZER" ]] || { echo "apkanalyzer not found"; exit 2; }

CLASSES="$(mktemp)"
"$ANALYZER" dex packages --defined-only "$APK" > "$CLASSES"
echo "Classes defined in APK: $(grep -c '^C' "$CLASSES")"

REQUIRED=(
  digital.anchorstudio.soundprint.ClapMoodScanWorker
  digital.anchorstudio.soundprint.TwinSenseScanWorker
  digital.anchorstudio.soundprint.SoundprintMusicImportWorker
  digital.anchorstudio.soundprint.ListeningStatsSyncWorker
  digital.anchorstudio.soundprint.RoutineIntelligenceSyncWorker
  digital.anchorstudio.soundprint.SoundprintIntelligenceWorker
  ai.onnxruntime.OrtSession
  org.jaudiotagger.audio.AudioFileIO
)

missing=0
for name in "${REQUIRED[@]}"; do
  if grep -qE "[[:space:]]${name//./\\.}\$" "$CLASSES"; then
    echo "ok       $name"
  else
    echo "MISSING  $name (removed or renamed by R8)"
    missing=1
  fi
done

if grep -qF '$$serializer' "$CLASSES"; then
  echo "ok       kotlinx.serialization \$\$serializer classes present"
else
  echo "MISSING  kotlinx.serialization \$\$serializer classes"
  missing=1
fi

exit "$missing"
