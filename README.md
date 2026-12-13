# Soundprint

An offline-first Android music player built with **Kotlin** and **Jetpack Compose**. Play and organize the music already on your phone, with no streaming service and no account, and discover it by mood using on-device AI.

> **Status:** under active development. Features and the app experience are still being built.

<!-- Add 3-4 screenshots or a short GIF here. Suggested order: Library, Now Playing, Mood Discovery, Vibe Blender -->
<!--
<p align="center">
  <img src="docs/screenshots/library.png" width="22%" />
  <img src="docs/screenshots/now-playing.png" width="22%" />
  <img src="docs/screenshots/discover.png" width="22%" />
  <img src="docs/screenshots/blender.png" width="22%" />
</p>
-->

## Features

- **Local library:** import folders or individual files. Your original audio files are never modified or deleted.
- **Solid playback:** background playback with a media notification, lock-screen controls, queue restore, gapless playback and optional crossfade.
- **Background import:** keeps running when you rotate the phone or leave the app.
- **Organization:** albums, artists, playlists and smart playlists, plus listening statistics.
- **Mood Discovery:** on-device CLAP2 audio embeddings match your songs against 36 vibes across six categories (Late Night, Main Character, Chill, Focus, Feels, Groove). No audio leaves the device.
- **Vibe Blender** (included with the Discover Pro unlock): blend any two vibes with an adjustable balance, preview how many tracks match, then play the top 30 or save them as a playlist.
- **Twinsense:** finds duplicate and alternate versions of tracks using on-device audio fingerprints. Removed tracks go to a Recycle Bin for 30 days.
- **Optional lyrics lookup:** the only feature that uses the network. It contacts LRCLIB (lrclib.net) and, as fallbacks, api.lyrics.ovh and api.betterlyrics.org (word-timed lyrics), sending the song title, artist, album and length.

## Privacy

Soundprint works fully offline. Audio analysis happens on your device, and the only network call is the optional lyrics lookup described above.

## Tech stack

- Kotlin, Jetpack Compose, Material 3
- AndroidX Media3 (ExoPlayer, MediaSession)
- WorkManager for durable background imports and mood scans
- SQLite (write-ahead logging) for the library
- ONNX Runtime for on-device audio analysis
- Google Play Asset Delivery for the quantized CLAP2 audio encoder

## Building

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

For release builds, run `./gradlew bundleRelease`. The CLAP2 model ships as an on-demand Play asset pack; see [How Mood Discovery works](docs/how-it-works.md) for how the model is exported and verified.

## Documentation

- [How Mood Discovery works](docs/how-it-works.md): CLAP2 export, embedding, scoring and Vibe Blender internals

## App icon

The launcher icon is an adaptive icon (background, foreground and monochrome layers) in `app/src/main/res/mipmap-*`. The 512 px Play Store version is `app/src/main/ic_launcher-playstore.png`.

## License

<!-- Add a LICENSE file to the repo root, then name it here. -->
