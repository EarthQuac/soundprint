#!/usr/bin/env bash
set -euo pipefail

# Official Spleeter 2-stem FP16 ONNX export mirrored with its weight-specific MIT license.
# SHA-256 pins prevent silently substituting different model weights.
DESTINATION="${1:-build/prime-models}"
REPOSITORY="https://huggingface.co/ADI98211/spleeter-2stems-onnx-fp16/resolve/main"
mkdir -p "$DESTINATION"

curl --fail --location --retry 3 "$REPOSITORY/vocals.fp16.onnx" \
  --output "$DESTINATION/vocals.fp16.onnx"
curl --fail --location --retry 3 "$REPOSITORY/accompaniment.fp16.onnx" \
  --output "$DESTINATION/accompaniment.fp16.onnx"
curl --fail --location --retry 3 "$REPOSITORY/LICENSE.spleeter" \
  --output "$DESTINATION/LICENSE.spleeter"

echo "24cef84aedcd1fe87c0b743ef3370ad34dc1fabf6c9014d6128a75a538c7b668  $DESTINATION/vocals.fp16.onnx" | sha256sum --check -
echo "d14cea55793cc531a5875f5f4da08207d1c5ab9292e8e0099a104eecb014fcc0  $DESTINATION/accompaniment.fp16.onnx" | sha256sum --check -
grep -qi "MIT License" "$DESTINATION/LICENSE.spleeter"
grep -q "Permission is hereby granted" "$DESTINATION/LICENSE.spleeter"

echo "Verified Spleeter model weights and bundled MIT license in: $DESTINATION"
