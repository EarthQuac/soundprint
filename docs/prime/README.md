# Prime Phase 1 — Spleeter device proof

This is a **debug-only proof harness**, not the Prime product feature. It does not change playback, Aura Mode, Twin Sense, the production audio pipeline, or app navigation.

## Model and licenses

Prime Phase 1 uses the paired Spleeter 2-stem FP16 ONNX models:

- Model repository and weight-specific license: [ADI98211/spleeter-2stems-onnx-fp16](https://huggingface.co/ADI98211/spleeter-2stems-onnx-fp16).
- Original trained model: [Deezer Spleeter](https://github.com/deezer/spleeter), 2-stem (vocals + accompaniment).
- The model repository includes `LICENSE.spleeter`, the MIT license for the pretrained Spleeter weights. The weights are not treated as licensed merely because the converter is open source.
- The ONNX export is derived from the sherpa-onnx Spleeter export. The sherpa-onnx conversion/reference implementation is Apache-2.0; that code license is separate from the pretrained-weight license.
- Runtime: Soundprint's existing `com.microsoft.onnxruntime:onnxruntime-android:1.22.0`, MIT.

The model download script pins and verifies both ONNX SHA-256 hashes and downloads the weight license alongside them. Do not replace either model without rechecking the new weights' license and updating the hashes.

| File | SHA-256 |
|---|---|
| `vocals.fp16.onnx` | `24cef84aedcd1fe87c0b743ef3370ad34dc1fabf6c9014d6128a75a538c7b668` |
| `accompaniment.fp16.onnx` | `d14cea55793cc531a5875f5f4da08207d1c5ab9292e8e0099a104eecb014fcc0` |

## Tensor and audio contract

The paired models expose one float32 input named `x` and one float32 output named `y`:

- Input: `[2, num_splits, 512, 1024]`
- Output: `[2, num_splits, 512, 1024]`
- Channel axis: stereo (2)
- Model frames per split: 512
- Magnitude bins supplied to the model: 1024

The device test validates the actual loaded input/output names, tensor types and shapes before inference. It performs the model's magnitude-mask workflow: calculate channel-wise STFT magnitudes, run the vocals and accompaniment networks, form complementary squared-magnitude masks, apply those masks to the original complex spectrum, then reconstruct each stem.

Kotlin DSP settings:

- Sample rate: 44,100 Hz (input is decoded and resampled on-device).
- FFT size: 4096.
- Hop: 1024.
- Window: Hann.
- STFT: non-centred, with 2049 one-sided bins.
- The model consumes bins 0–1023; bins above that are zeroed during reconstruction, matching the documented export inference path.

## Run on a physical Android device

Use a debug build and a physical phone. The test requires a local audio file of at least 30 seconds and the two model files. Nothing is downloaded by the app and no audio is sent to a server.

1. Download and hash-verify the weights on your development computer:

   ```bash
   bash tools/prime/download-spleeter-models.sh
   ```

2. Prepare a 30-second or longer local test clip. Any audio format supported by Android's `MediaExtractor`/`MediaCodec` decoder is accepted. It is decoded to stereo 44.1 kHz PCM by the test.

3. Install the debug APK and copy the files into the app-specific external-files directory:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb shell mkdir -p /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-models
   adb push build/prime-models/vocals.fp16.onnx /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-models/
   adb push build/prime-models/accompaniment.fp16.onnx /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-models/
   adb push /path/to/your-30-second-test-track.mp3 /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-input.wav
   ```

   The final filename is only a path; the decoder detects the real audio format. Use a filename with the real extension if preferred and pass it with the `primeInput` instrumentation argument.

4. Run the device test:

   ```bash
   ./gradlew :app:connectedDebugAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=digital.anchorstudio.soundprint.PrimeSpleeterDebugTest
   ```

   Or run it with explicit app-specific paths using Android's instrumentation runner arguments:
   
   ```bash
   adb shell am instrument -w \
     -e class digital.anchorstudio.soundprint.PrimeSpleeterDebugTest \
     -e primeInput /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-input.wav \
     -e primeVocalsModel /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-models/vocals.fp16.onnx \
     -e primeAccompanimentModel /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-models/accompaniment.fp16.onnx \
     com.anchorstudios.soundprint.test/androidx.test.runner.AndroidJUnitRunner
   ```

5. Collect the generated files and timing log:

   ```bash
   adb pull /sdcard/Android/data/com.anchorstudios.soundprint/files/prime-debug-output ./prime-debug-output
   adb logcat -d -s PrimeSpleeterDebug:I
   ```

The test writes `vocals.wav` and `accompaniment.wav` as 44.1 kHz, stereo, 16-bit PCM, 30 seconds each. The `PRIME_BENCHMARK` log records decode, STFT, both-model inference, each iSTFT/WAV write, total elapsed time, model/device details and output sizes.

CI compiles the instrumentation APK but does not run this hardware-dependent test on a hosted emulator. The 30-second inference time must be measured on the target low-end phone (Tecno Spark 40 class) before Phase 1 can be approved.

## How to swap the model

Only replace the two paired ONNX files with a model trained/exported for this same contract, or update the test's validated tensor contract and preprocessing together. Update the pinned SHA-256 values in `tools/prime/download-spleeter-models.sh`, recheck the actual pretrained-weight license (not just the exporter/runtime license), retain the license file and attribution, and rerun the full physical-device test. A model with different FFT, hop, channel, bin, normalization or tensor dimensions is not a drop-in replacement.

## Known limitations / not yet proven

- This test is a one-time 30-second model proof, not the chunked, overlap-aware production worker.
- It processes 512-frame blocks without crossfading adjacent blocks; boundary artifacts are possible. Phase 2 must add overlap/crossfade and bounded-memory processing.
- The Spleeter export uses only the first 1024 of 2049 one-sided FFT bins. The documented path therefore drops frequencies above roughly 11 kHz; cymbals and other high-frequency material can sound dull.
- Spleeter is not lossless. Vocal leakage, instrumental leakage, transient smearing and artifacts depend on the source mix.
- The current proof outputs PCM WAV only. It does not implement FLAC/AAC storage, caching, cancellation, WorkManager, playback integration or UI.
- The test logs timing and writes actual stems; it does not automatically score perceptual quality. Listen to both output files and record subjective issues.
- No Tecno Spark 40 benchmark or listening evaluation has been performed yet. Do not infer its performance from a different SoC's published benchmark.
- Do not proceed to Phase 2 until the model loads on-device, both WAVs are verified/listened to, and measured inference time for 30 seconds is reviewed.
