# Soundprint

Soundprint is an offline-first Android music player built with **Kotlin** and **Jetpack Compose**. It is designed for people who want to enjoy and organize the music already stored on their devices, without needing a streaming service or an account.

The goal is to bring your music library together in one clean experience, with music discovery based on your own collection.

## Features

- Aura Mode (Pro): swipe between Silk, Infinity, Pulse, Eclipse and Dreamspace during playback. Tap to reveal the visualizer and sound controls. All five environments use OpenGL ES 3.0 and artwork colours. Infinity travels continuously through a twisting tunnel. The other four react to local PCM analysis. Original sound keeps visual analysis active without adding Aura effects.
- Local library: import folders or individual files; the original audio files are never modified or deleted.
- Background playback with a media notification, lock-screen controls, queue restore, gapless playback and optional crossfade.
- Background music import that keeps running when you rotate the phone or leave the app.
- Albums, artists, playlists and smart playlists, plus listening statistics.
- Mood discovery: on-device CLAP2 audio embeddings are compared against 17 curated descriptions: nine Main Moods (Feel good, Energize, Romantic, Focus, Sleep, Peaceful, Sad, Party and Hype) and eight Moments (Running in the morning, Unwinding after work, Driving on a rainy night, Walking at night, On the road, Working out, Studying and Winding down). Each scanned song stores its saved mood-profile scores for quick insights. Source-bound profiles are validated against the current audio metadata. No audio leaves the device.
- Vibe Blender (included with the Discover Pro unlock): blend two to six of the nine current Main Moods with adjustable weights, using each song's saved CLAP2 mood-profile scores. Moments are intentionally excluded. Preview matching-library counts, rank tracks, play the top 30 or save them as a playlist.
- [Adaptive scan timing](docs/SCAN_PERFORMANCE.md) learns locally from real Mood Scan and TwinSense work, shows remaining time when enough evidence exists and adjusts scheduling to protect playback.
- Twinsense: finds duplicate and alternate versions of tracks with on-device audio fingerprints. Removed tracks go to a Recycle Bin for 30 days.
- Optional lyrics lookup. This is the only feature that uses the network. It contacts LRCLIB (lrclib.net) and, as fallbacks, api.lyrics.ovh and api.betterlyrics.org (word-timed lyrics), sending the song title, artist, album and length.

## Project status

Soundprint is under active development. Features and the app experience are still being built.

## Tech stack

- Kotlin, Jetpack Compose, Material 3
- AndroidX Media3 (ExoPlayer, MediaSession)
- WorkManager for durable background music imports and mood scans
- SQLite (write-ahead logging) for the library
- ONNX Runtime for on-device audio analysis
- Install-time Google Play Asset Delivery for the quantized CLAP2 audio encoder

## Building

```
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

CLAP2 uses the `laion/clap2-small-audioxl-s1B` audio tower exported to ONNX and dynamically quantized to int8. The exporter also computes all 17 normalized curated mood and moment prompt vectors, which are bundled directly in the APK. The ONNX waveform input supports dynamic batch and sample axes; the export workflow validates multiple lengths and batch sizes against the reference model. The current scanner decodes distributed sections of up to 20 seconds at 32 kHz mono and checks additional gaps when evidence is uncertain. It skips constant windows and pads tails shorter than a second only for inference. It combines unit vectors by actual sample count and scores the pooled vector against all 17 prompts. Secondary matches must also clear the confidence threshold after accounting for the length of the mean vector. Instrumental Only requires a match to the instrumental prompt above the non-music controls, an average instrumental advantage of at least 0.01 in cosine similarity, and no window where the vocal prompt ties or wins. This is a conservative estimate from CLAP2, so brief voices can still be missed.

Incompatible earlier profiles and embeddings are ineligible. The next permitted scan reprocesses the selected library, including songs with manual mood corrections. Corrections still take priority for mood selection. Completed sampled profiles store the mean and peak vocal contrasts alongside the mood scores and the source-bound pooled embedding. Prompt-only updates can reuse compatible sampled evidence. Audio inference stays on-device. Vibe Blender blends two to six of the nine current Main Moods using relative user weights and each song's saved per-mood cosine similarities, normalized by the magnitude of the combined mood vector. Moments are not blend inputs. It streams current, source-validated profiles from SQLite and retains only the requested top results in memory, without running a second audio-inference pass. Mood Discovery and Vibe Blender share the same Discover Pro entitlement; Blender is a tool inside Discover, not a separate Pro-page feature. Run `python scripts/export_clap2.py` when refreshing the generated model; Gradle verifies its pinned SHA-256 and packages it in the install-time `clapmodels` Play asset pack for release builds (`./gradlew bundleRelease`). The exporter uses the validated CLAP2 OpenCLIP audio tower and text encoder.

Play installs CLAP2 with the app. Standalone debug APKs include it in their base assets. Use the full APK set when testing a Play release. A base APK alone lacks the model. With verified Pro access and local music access, new audio can be analysed offline from the first scan. First sign-in or entitlement verification can still need connectivity. The worker verifies the installed bytes against the pinned checksum before opening ONNX. A damaged installation needs an app update or reinstall. Saved matches and manual corrections remain available without starting ONNX.

## App icon

The launcher icon is an adaptive icon (background, foreground and monochrome layers) in `app/src/main/res/mipmap-*`. The 512 px Play Store version is `app/src/main/ic_launcher-playstore.png`.
