# Prime — on-device Spleeter separation

Prime is being integrated into Soundprint as a Pro feature. Its entry point is a separate **Prime** page opened from **Now Playing → Quick actions → Audio Lab**. The Prime interface is not embedded into the Audio Lab panel.

## What is implemented

- A dedicated Prime page opened from Now Playing → Quick actions → Audio Lab. The Prime page is separate from the Audio Lab panel and uses Soundprint's shared Pro gate, theme and page surface.
- Automatic library preparation: enabling the switch queues all currently available songs. Newly imported songs are appended to the durable queue while automatic preparation remains enabled.
- One persistent WorkManager queue processes songs sequentially. Per-track state is persisted as queued, processing, ready, failed or paused, and completed stems are reused when the source metadata still matches.
- The verified ONNX model pair is installed once and reused across songs in the same app process. The queue reports model download, audio decoding, STFT analysis, individual vocals/accompaniment model windows, reconstruction and segment-save stages.
- Two independent live faders: **Vocals** and **Beats**. Both stems play together; lowering either slider mutes only that stem. Slider changes only adjust player volume and never trigger model inference.
- WorkManager foreground progress uses one quiet, low-importance notification with a compact title, current song and aggregate progress. A single specific completion notification reports the number ready and any failures. No full-screen notification is used.
- On-device separation through ONNX Runtime. Music audio is decoded locally and is never uploaded.
- Track-stem caching keyed by track ID, modified timestamp, source size and duration.
- A two-player preview that does not replace the MediaSession queue. The original player's position and play state are restored when Prime preview closes.
- Verified Pro entitlement is checked before queue processing and at the worker boundary.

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

The production engine processes the track in 15-second windows with 2-second overlaps, and the 512-frame model windows also overlap by 64 frames. It crossfades the output boundaries to limit memory use and reduce boundary clicks. Progress reports the active decode, analysis, model-inference window, reconstruction and save stage rather than appearing idle throughout model inference.

## Test it from the phone

1. Install the newest Soundprint debug APK from the repository's GitHub Actions artifact.
2. Open Soundprint and play a song from your local library.
3. Open **Now Playing → Quick actions → Audio Lab → Prime**.
4. Turn on **Automatic library preparation** to queue all available songs, including songs imported later. Keep the phone online for the first model download.
5. Leave Prime or Soundprint while WorkManager prepares songs sequentially. A quiet notification identifies the current song and reports aggregate progress; the completion notification reports ready and failed counts.
6. When a song is ready, open Prime and use the **Vocals** and **Beats** sliders together. Set either to 0% to mute that stem. Moving sliders does not run the model.
7. With automatic preparation off, **Prepare this song** queues only the current song.

Prime requires verified Soundprint Pro access. If the current track is unavailable or there is not enough free storage for the two WAV stems, the page reports the reason instead of starting a partial job.

The older `PrimeSpleeterDebugTest` instrumentation test remains in the repository for engineering diagnostics. It is not required for ordinary in-app testing and still requires a development computer/ADB to run.

## Output and known limitations

- Stems are stored in app-private storage as 44.1 kHz stereo PCM16 WAV files.
- The Prime page controls live playback of the prepared stems; a user-facing export/share action and cache-management controls are not yet implemented.
- The Spleeter export uses only the first 1024 of 2049 one-sided FFT bins. Frequencies above roughly 11 kHz are dropped, so cymbals and other high-frequency material can sound dull.
- Spleeter is not lossless. Vocal leakage, instrumental leakage, transient smearing and artifacts depend on the source mix.
- The pitch slider changes preview pitch with Media3 playback parameters; it does not rewrite the saved vocal WAV.
- Model weights are stored in app-private storage after the first download. They are not bundled into the debug APK.
- No physical-device run, listening-quality review, or Tecno Spark 40-class performance benchmark has been completed in this environment. The code and CI build are not proof of real-time performance or acceptable separation quality on the target phone.
- If the low-end device is slow or runs out of memory, reduce segment size or inference threads and rerun the physical-device evaluation before declaring Prime production-ready.

## Engineering-only model download

For local development or the retained instrumentation test, `tools/prime/download-spleeter-models.sh` downloads the same pinned model pair and verifies their hashes and licence. Normal app testing does not require this script.
