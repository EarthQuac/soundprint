# On-device scan timing

## What the estimates mean

The guided Mood Scan card and TwinSense tab show the expected processing time for the current library. A fresh installation starts with “Estimating scan time…”. Soundprint needs at least five valid observations and evidence for the work still ahead. It cannot estimate a device import before discovering the files. Scans with a central estimate of at least 30 minutes get a charging recommendation and the choice to scan now, wait for charging or cancel. An explicit background scan preference continues to allow unattended work.

The worker and the UI use the same elapsed-realtime deadline. They convert it to the local clock for display, including the date when a scan crosses midnight. A stage estimate is labelled separately and has no projected completion time for the whole scan. During a pause, charging wait or retry, the display keeps the counts and drops the deadline. A force-stop can defer Android work until the next launch. The existing Mood Scan boot policy requires explicit resume after a restart.

## Calibration and measurement

- The planner uses the same source and cache validation rules as scanning. Valid mood results need no work. A compatible embedding with evidence needs only rescoring. Advanced TwinSense checks the versioned fingerprint cache independently of the file signature cache. Basic retains its sequential 150 ms per-track delay even with cached signatures.
- Before calibration, up to eight pending songs are chosen across format, duration, file size and audio metadata groups. They count as normal work. Explicit Mood priorities win over calibration and the remaining untouched queue keeps title order. Small libraries contribute whatever observations they have.
- The audio reader records bytes and time spent in extractor reads, decoder work and PCM callbacks. The scanner times model preparation, ONNX execution, signature reads, fingerprint generation, index writes and matching. These are timings of actual application calls and can include OS caching. No synthetic file benchmark runs.
- Audio cost per millisecond of planned coverage includes the cost of extra sections actually requested by the unchanged signal checks. Format-specific rates blend into the general rate when little evidence exists. A measured overlap ratio accounts for simultaneous TwinSense workers. A bounded rolling mean, absolute deviation and completion-time smoothing limit jumps. Ranges describe uncertainty and are not statistical guarantees.
- TwinSense uses title frequencies and duration-compatible pairs to project index work and candidate volume. A real walk replaces the projection with an exact pair count. Comparison cost uses the remaining pairs and measured per-pair time. Grouping uses track and match counts. Without prior measurements for later stages Soundprint can report the current stage alone.
- The local profiles for Mood, Basic and Advanced are independent. A completed uninterrupted estimate can adjust future predictions through a bounded actual-to-predicted ratio. Individual stale metrics expire after 45 days. App, OS, capacity class, model and algorithm revisions invalidate incompatible timing data without deleting compatible scan results. Change the timing revision when the execution strategy changes.

## Resource policy and recovery

DevicePerformanceManager samples Android services on demand. It uses available processors, CPU headroom when supported, system memory, battery, power saver, thermal status and playback. Processor information stays in memory. Older releases use battery temperature when thermal status is unavailable. Limits apply immediately. Recovery uses cooldowns. Work stays within the existing scan, heavy-audio and decoder permits. The scheduler changes concurrency, pacing and cache pressure. No device class changes section coverage, model inputs, scoring or matching.

Mood Scan commits profiles per song and verifies partial window vectors before reuse. Its notification and charging-only option retain the five-minute continuous charging rule. TwinSense uses WorkManager charging constraints. Manual pause cancels the active worker and keeps its session for explicit resume. Automatic holds return work to WorkManager with backoff, releasing resources. A temporary scheduling delay does not become part of the next timing sample.

TwinSense SQLite state slot 1 remains the last published result. Slot 2 records indexed counts and the committed comparison offset. Slot 3 stores the candidate count. The request, mode, algorithm and ordered source metadata must match on recovery. Otherwise a new index is built using still-valid signatures and fingerprints. Index pages and comparison batches commit their progress transactionally. A resumed walk can enumerate keys again but skips committed comparisons. An interrupted publication rebuilds groups within a new transaction. An unfinished batch can be replayed.

The private timing preferences contain numeric aggregates and bounded format and condition categories. They contain no song IDs, file paths, audio, account data or hardware identifiers. WorkManager progress and SQLite retain their separate operational state. Android backup rules exclude the measurements. They are never attached to telemetry or sent to a server. Clearing local analysis or the library clears performance learning.

## Verification

Run `./gradlew testDebugUnitTest testReleaseUnitTest assembleDebug assembleDebugAndroidTest assembleRelease`. ScanPerformanceTest covers scheduling, learning and forecasts. ScanRecoveryTest exercises Android preferences, clock formatting, worker data and interrupted SQLite staging. The existing ScanSamplingDeviceTest and ClapOfflineModelTest require an Android device or emulator. Physical playback continuity, temperature, battery use and wall-clock prediction errors need measurement on representative devices.
