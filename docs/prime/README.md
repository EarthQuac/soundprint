# Prime — on-device Spleeter separation

Prime is being integrated into Soundprint as a Pro feature. Its entry point is a separate **Prime** page opened from **Now Playing → Quick actions → Audio Lab**. The Prime interface is not embedded into the Audio Lab panel.

## What is implemented

- A Prime entry card in Audio Lab, using Soundprint's shared Pro gate, Pro badge, theme and modal/page surface.
- A dedicated Prime page with **Vocals**, **Beat**, and **Blend** listening modes.
- A vocal-level slider and an independent vocal-pitch slider.
- An in-app model installer. On first use, Soundprint downloads the two ONNX model files into app-private storage, verifies their SHA-256 hashes, downloads and verifies the MIT weight licence, and then keeps the models locally. No ADB, computer, or manual file copying is required for normal app use.
- On-device separation through ONNX Runtime. Music audio is decoded locally; it is not uploaded.
- WorkManager foreground processing with progress and cancellation. Leaving the Prime page does not cancel the job.
- Track-stem caching keyed by track ID, modified timestamp, source size and duration.
- A two-player preview for vocal and accompaniment stems. Preview never replaces the MediaSession queue; when Prime closes, the original player position and play state are restored.

The ONNX weights are **not embedded in the APK**. The first Prime run needs an internet connection to install them; subsequent separations can use the installed model files offline, subject to the app's Pro entitlement verification. The model download is separate from the user's music: Soundprint does not send audio to the model host.

## Model and licenses

Prime uses the paired Spleeter 2-stem FP16 ONNX models:

- Model repository and weight-specific licence: [ADI98211/spleeter-2stems-onnx-fp16](https://huggingface.co/ADI98211/spleeter-2stems-onnx-fp16).
- Original trained model: [Deezer Spleeter](https://github.com/deezer/spleeter), vocals + accompaniment.
- The model repository provides `LICENSE.spleeter`, the MIT licence for the pretrained Spleeter weights. The pretrained weights are not treated as licensed merely because the converter is open source.
- The ONNX export is derived from the sherpa-onnx Spleeter export. The sherpa-onnx conversion/reference implementation is Apache-2.0; that code licence is separate from the pretrained-weight licence.
- Runtime: Soundprint's existing `com.microsoft.onnxruntime:onnxruntime-android:1.22.0`, MIT.

The in-app installer pins and verifies both model SHA-256 hashes and verifies the downloaded MIT licence text. Do not replace either model without rechecking the pretrained-weight licence and updating the hashes.

| File | SHA-256 |
|---|---|
| `vocals.fp16.onnx` | `24cef84aedcd1fe87c0b743ef3370ad34dc1fabf6c9014d6128a75a538c7b668` |
| `accompaniment.fp16.onnx` | `d14cea55793cc531a5875f5f4da08207d1c5ab9292e8e0099a104eecb014fcc0` |

## Model tensor and audio contract

The paired models expose one float32 input named `x` and one float32 output named `y`:

- Input: `[2, num_splits, 512, 1024]`
- Output: `[2, num_splits, 512, 1024]`
- Channel axis: stereo (2)
- Model frames per split: 512
- Magnitude bins supplied to the model: 1024

The production engine validates the loaded input/output names, tensor types and shapes before inference. It calculates channel-wise STFT magnitudes, runs the vocals and accompaniment networks, forms complementary squared-magnitude masks, applies those masks to the original complex spectrum, then reconstructs each stem.

DSP contract:

- Sample rate: 44,100 Hz (decoded and resampled on-device).
- FFT size: 4096.
- Hop: 1024.
- Window: Hann.
- STFT: non-centred, with 2049 one-sided bins.
- The model consumes bins 0–1023; bins above that are zeroed during reconstruction, matching the documented export inference path.

The production engine processes the track in 15-second windows with 2-second overlaps, and the 512-frame model windows also overlap by 64 frames. It crossfades the output boundaries to limit memory use and reduce boundary clicks.

## Test it from the phone

1. Install the newest Soundprint debug APK from the repository's GitHub Actions artifact.
2. Open Soundprint and play a song from your local library.
3. Open **Now Playing → Quick actions → Audio Lab → Prime**.
4. On first use, tap **Install Prime and separate**. Keep the phone online while the two models and their licence are downloaded and verified.
5. Wait for the foreground processing progress to complete. You can leave the page while the WorkManager job continues.
6. Try **Vocals** to hear the isolated singer, **Beat** to hear the accompaniment without the vocal stem, or **Blend** to mix both.
7. Adjust **Vocal level** and **Vocal pitch**. Pitch changes only the vocal preview; the instrumental stays at its original pitch.

Prime requires verified Soundprint Pro access. If the current track is unavailable or there is not enough free storage for the two WAV stems, the page reports the reason instead of starting a partial job.

The older `PrimeSpleeterDebugTest` instrumentation test remains in the repository for engineering diagnostics. It is not required for ordinary in-app testing and still requires a development computer/ADB to run.

## Output and known limitations

- Stems are stored in app-private storage as 44.1 kHz stereo PCM16 WAV files.
- The current Prime page previews the stems; a user-facing export/share action and cache-management controls are not yet implemented.
- The Spleeter export uses only the first 1024 of 2049 one-sided FFT bins. Frequencies above roughly 11 kHz are dropped, so cymbals and other high-frequency material can sound dull.
- Spleeter is not lossless. Vocal leakage, instrumental leakage, transient smearing and artifacts depend on the source mix.
- The pitch slider changes preview pitch with Media3 playback parameters; it does not rewrite the saved vocal WAV.
- Model weights are stored in app-private storage after the first download. They are not bundled into the debug APK.
- No physical-device run, listening-quality review, or Tecno Spark 40-class performance benchmark has been completed in this environment. The code and CI build are not proof of real-time performance or acceptable separation quality on the target phone.
- If the low-end device is slow or runs out of memory, reduce segment size or inference threads and rerun the physical-device evaluation before declaring Prime production-ready.

## Engineering-only model download

For local development or the retained instrumentation test, `tools/prime/download-spleeter-models.sh` downloads the same pinned model pair and verifies their hashes and licence. Normal app testing does not require this script.
