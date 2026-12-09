# Soundprint

Soundprint is an offline-first Android music player built with **Kotlin** and **Jetpack Compose**. It is designed for people who want to enjoy and organize the music already stored on their devices, without needing a streaming service or an account.

The goal is to bring your music library together in one clean experience, with music discovery based on your own collection.

## Features

- Local library: import folders or individual files; the original audio files are never modified or deleted.
- Background playback with a media notification, lock-screen controls, queue restore, gapless playback and optional crossfade.
- Background music import that keeps running when you rotate the phone or leave the app.
- Albums, artists, playlists and smart playlists, plus listening statistics.
- Mood discovery: on-device CLAP2 audio embeddings are compared directly against each selected vibe across all 36 prompts in Late Night, Main Character, Chill, Focus, Feels and Groove. Each scanned song also stores its top three vibe matches for quick insights. Source-bound, normalized embeddings live in SQLite; changed audio metadata invalidates stale vectors. No audio leaves the device.
- Vibe Blender (included with the Discover Pro unlock): blend any two of the 36 vibe vectors with an adjustable balance, preview matching-library counts, rank tracks by cosine similarity, play the top 30 or save them as a playlist. It reuses cached embeddings and does not re-decode tracks.
- Twinsense: finds duplicate and alternate versions of tracks with on-device audio fingerprints. Removed tracks go to a Recycle Bin for 30 days.
- Prime (Pro): separates vocals and accompaniment on-device with Spleeter 2-stem ONNX models, then previews the isolated stems with vocal-level and pitch controls.
- Optional lyrics lookup. This is the only feature that uses the network. It contacts LRCLIB (lrclib.net) and, as fallbacks, api.lyrics.ovh and api.betterlyrics.org (word-timed lyrics), sending the song title, artist, album and length.

## Project status

Soundprint is under active development. Features and the app experience are still being built.

## Tech stack

- Kotlin, Jetpack Compose, Material 3
- AndroidX Media3 (ExoPlayer, MediaSession)
- WorkManager for durable background imports and Prime stem separation
- SQLite (write-ahead logging) for the library
- ONNX Runtime for on-device audio analysis
- Google Play Asset Delivery for the quantized CLAP2 audio encoder

## Building

```
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

CLAP2 uses the `laion/clap2-small-audioxl-s1B` audio tower exported to ONNX and dynamically quantized to int8. The exporter also computes all 36 normalized categorized vibe prompt vectors, which are bundled directly in the APK. The ONNX waveform input supports dynamic batch and sample axes; the export workflow validates multiple lengths and batch sizes against the reference model. Android decodes each track to 32 kHz mono float audio, selects a centered 20-second window (or the full track when shorter), and compares the normalized audio embedding to the selected vibe vector using cosine similarity. Mood Discovery scores all 36 vibes independently and stores every score meeting the shared cosine threshold, so overlapping moods remain searchable instead of being truncated to three labels. The highest-scoring vibe remains the primary insight, while secondary moods stay available to Find by mood and smart playlists. A profile-version bump triggers reclassification from cached audio embeddings when the prompt catalog or scoring contract changes, without re-decoding tracks or downloading the ONNX model. Audio inference stays on-device. Vibe Blender combines two to six distinct normalized vibe vectors using relative user weights, normalizes the weighted blend, and ranks only current, source-validated cached track embeddings by cosine similarity (default minimum 0.22); its live count and ranked preview share one streaming database pass; only the requested top results are retained in memory. Mood Discovery and Vibe Blender share the same Discover Pro entitlement; Blender is a tool inside Discover, not a separate Pro-page feature. Run `python scripts/export_clap2.py` when refreshing the generated model; Gradle verifies its pinned SHA-256 and packages it in the on-demand Play asset pack for release builds (`./gradlew bundleRelease`). The exporter uses the validated CLAP2 OpenCLIP audio tower and text encoder.

## Prime

Prime is available from **Now Playing → Quick actions → Audio Lab → Prime** for verified Pro users. It opens its own page rather than embedding the controls into Audio Lab. The first run downloads and hash-verifies the MIT-licensed Spleeter ONNX models inside Soundprint; no computer, ADB or manual model copying is required. WorkManager performs on-device separation into vocals and accompaniment stems, and the Prime page previews Original, Prime Beat or Prime Vocals with vocal-level and pitch controls. See [docs/prime/README.md](docs/prime/README.md) for the model licence, tensor/DSP contract, in-app test steps and known limitations. Physical-device performance and listening quality still need validation on the target low-end phone.

## App icon

The launcher icon is an adaptive icon (background, foreground and monochrome layers) in `app/src/main/res/mipmap-*`. The 512 px Play Store version is `app/src/main/ic_launcher-playstore.png`.
