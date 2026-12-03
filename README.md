# Soundprint

Soundprint is an offline-first Android music player built with **Kotlin** and **Jetpack Compose**. It is designed for people who want to enjoy and organize the music already stored on their devices, without needing a streaming service or an account.

The goal is to bring your music library together in one clean experience, with music discovery based on your own collection.

## Features

- Local library: import folders or individual files; the original audio files are never modified or deleted.
- Background playback with a media notification, lock-screen controls, queue restore, gapless playback and optional crossfade.
- Background music import that keeps running when you rotate the phone or leave the app.
- Albums, artists, playlists and smart playlists, plus listening statistics.
- Mood discovery: on-device CLAP2 audio embeddings match music against bundled mood vectors. No audio leaves the device.
- Twinsense: finds duplicate and alternate versions of tracks with on-device audio fingerprints. Removed tracks go to a Recycle Bin for 30 days.
- Optional lyrics lookup. This is the only feature that uses the network. It contacts LRCLIB (lrclib.net) and, as fallbacks, api.lyrics.ovh and api.betterlyrics.org (word-timed lyrics), sending the song title, artist, album and length.

## Project status

Soundprint is under active development. Features and the app experience are still being built.

## Tech stack

- Kotlin, Jetpack Compose, Material 3
- AndroidX Media3 (ExoPlayer, MediaSession)
- WorkManager for durable background imports
- SQLite (write-ahead logging) for the library
- ONNX Runtime for on-device audio analysis
- Google Play Asset Delivery for the quantized CLAP2 audio encoder

## Building

```
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

CLAP2 uses the `laion/clap2-small-audioxl-s1B` audio tower exported to ONNX and dynamically quantized to int8. The exporter also computes the eight normalized mood prompt vectors, which are bundled directly in the APK. Android decodes each track to 32 kHz mono float audio, selects a centered 20-second window (or the full track when shorter), and compares the normalized audio embedding to those vectors. Audio inference stays on-device. Run `python scripts/export_clap2.py` when refreshing the generated model; Gradle verifies its pinned SHA-256 and packages it in the on-demand Play asset pack for release builds (`./gradlew bundleRelease`). The checkpoint currently requires the model card's OpenCLIP loader fallback because its `clap2` config is not supported by the installed Transformers build; its traced NaFlex audio-token grid currently prevents dynamic sample lengths in ONNX, so the app supplies a fixed 20-second model window.

## App icon

The launcher icon is an adaptive icon (background, foreground and monochrome layers) in `app/src/main/res/mipmap-*`. The 512 px Play Store version is `app/src/main/ic_launcher-playstore.png`.
