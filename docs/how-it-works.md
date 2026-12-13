# How Mood Discovery works

This page covers the on-device audio pipeline behind Mood Discovery and Vibe Blender. For a feature overview, see the [README](../README.md).

## The model

Soundprint uses the `laion/clap2-small-audioxl-s1B` audio tower, exported to ONNX and dynamically quantized to int8.

- The exporter validates the OpenCLIP audio tower and text encoder.
- The ONNX waveform input supports dynamic batch and sample axes. The export workflow checks multiple lengths and batch sizes against the reference model.
- The exporter also computes all 36 normalized, categorized vibe prompt vectors, which are bundled directly in the APK.

### Refreshing the model

```bash
python scripts/export_clap2.py
```

Gradle verifies the model's pinned SHA-256 and packages it in the on-demand Play asset pack for release builds:

```bash
./gradlew bundleRelease
```

## Scanning a track

1. Android decodes the track to 32 kHz mono float audio.
2. A centered 20-second window is selected (or the full track, if it is shorter).
3. The window is run through the encoder to produce a normalized audio embedding.
4. The embedding is compared by cosine similarity against each vibe vector.

Source-bound, normalized embeddings are stored in SQLite. If a track's audio metadata changes, its stored vector is invalidated as stale.

## Scoring

Mood Discovery scores all 36 vibes independently and stores every score that meets the shared cosine threshold. Overlapping moods stay searchable instead of being cut down to three labels.

- The highest-scoring vibe is the primary insight.
- Secondary moods remain available to Find by mood and to smart playlists.
- Each scanned song also keeps its top three vibe matches for quick insights.

### Reclassification

A profile-version bump triggers reclassification from cached audio embeddings whenever the prompt catalog or scoring contract changes. This does not re-decode tracks or re-download the ONNX model.

## Vibe Blender

Vibe Blender is a tool inside Discover and shares the Discover Pro entitlement. It is not a separate Pro-page feature.

1. Combine two to six distinct normalized vibe vectors using relative user weights.
2. Normalize the weighted blend.
3. Rank only current, source-validated cached track embeddings by cosine similarity (default minimum 0.22).

The live match count and the ranked preview share one streaming database pass, and only the requested top results are kept in memory. No tracks are re-decoded.

## Privacy

All audio inference stays on-device. No audio leaves the phone.
