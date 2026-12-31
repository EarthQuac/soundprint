# Soundprint Master Components & Architecture Registry

This is the authoritative index of reusable UI and behavior governors in Soundprint. These are not optional examples: when a feature falls under a master's responsibility, use that master.

**Rule: reuse the master first; extend the master second; create a new reusable master only when no existing one fits. Never create a local imitation.**

All paths below are repository-relative and were checked against the current `main` tree on 2026-12-02.

## 1. Core layout, dialogs and tabs

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Soundprint tab/modal surface | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintTab.kt` | Shared adaptive tab/modal surface with centered-dialog and bottom-sheet presentations, context sizing, entrance animation, scroll behavior, header and actions | Use `SoundprintTab` for standard tab/dialog surfaces, artwork selection, Help, upgrade prompts and player settings. Use its context, title, optional `headerAction` beside Close, content, and action APIs; do not build a competing dialog shell. Opt into `sheetGestures` for Discover mood action sheets only. Other dialogs keep their dismissal rules. |
| Soundprint alert tab | `SoundprintTab.kt` | Alert-dialog-compatible surface | Use `SoundprintAlertTab` rather than a new custom alert shell. |
| Dialog compatibility entry point | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintOverlays.kt` | `SoundprintDialog` forwards standard dialogs through `SoundprintTab` | Preserve this bridge and use it where its API fits. |
| Add Music dialog | `SoundprintOverlays.kt` | Shared import-source chooser | Reuse `SoundprintAddMusicDialog` rather than creating a separate import chooser. |

## 2. Pro entitlement, sparkle marker and greyed-out feature presentation

Pro entitlement and feature enforcement remain part of Soundprint. **The only permitted Pro marker is the shared `ProFeatureBadge`: the original four-pointed Soundprint sparkle with four sharp curved arms, theme-primary fill and a champagne-gold `#E2BE68` outline.** Render the 16 dp sparkle alone for non-entitled users. Never use a star glyph, a `PRO` pill, or adjacent `PRO` text as the feature marker. Every Pro feature must reuse this exact component. Non-entitled Pro content must be consistently greyed out by `ProFeatureGate` (alpha 0.42) and route taps to the shared upgrade entry point without a lock icon, lock overlay or animation. Pro access is still enforced by account/entitlement checks at feature action and data boundaries; neither the marker nor dimming is security.

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Pro entitlement, badge and unlock reveal | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintProAccess.kt`, `ProAccess.kt`, and `SoundprintProUnlockAnimation.kt` | Verified Pro entitlement, shared four-point sparkle marker, non-entitled dimming and first-view unlock reveal | Use the shared `ProFeatureBadge` (four curved arms, theme fill, champagne-gold outline) for non-entitled Pro labels. `ProFeatureGate` dims non-entitled content and routes taps to upgrade; for entitled users it wraps the feature in `SoundprintProUnlockReveal`, which animates once per account/feature on first visibility. |
| Pro upgrade prompt | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintUpgradePrompt.kt` | Shared Pro upgrade prompt and benefit copy | Reuse the shared prompt when an action requires Pro, but present it without lock or sparkle artwork. |

**Required:** `SoundprintProUnlockAnimation.kt` owns the shared `SoundprintProUnlockReveal`. Every gated Pro feature uses it for a one-time first-view reveal after entitlement is verified. `ProFeatureBadge` remains the static four-point Soundprint sparkle and is hidden for entitled users. Non-entitled content is dimmed by `ProFeatureGate`; protected operations still verify entitlement at the action/controller/data boundary.

**Find by mood exception.** In `app/src/main/java/digital/anchorstudio/soundprint/SoundprintNowPlayingMood.kt`, keep the shared dimmed Pro gate and entitlement checks without a sparkle on the Find by mood button.

**Playlists exception.** Keep the original sparkle on the Smart playlists heading. Use the plus icon for New smart playlist and omit extra sparkles on smart playlist rows, search results, Playlist Intelligence menus and playback style choices. Keep the existing gates, dimming, upgrade actions and unlock reveals.

## 3. Menus and contextual actions

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Dropdown menu surface | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintOverlays.kt` | `SoundprintDropdownMenu` shared shape, palette, elevation, border and width | Use for three-dot/overflow and other contextual dropdowns. |
| Dropdown menu item | `SoundprintOverlays.kt` | `SoundprintMenuItem` typography, spacing, enabled/destructive states and icon treatment | Use for every standard menu row; do not hand-draw equivalent rows. |
| Menu divider | `SoundprintOverlays.kt` | `SoundprintMenuDivider` | Use to separate menu action groups consistently. |
| Song three-dot menu | `app/src/main/java/digital/anchorstudio/soundprint/ThreeDotMenu.kt` | `SoundprintThreeDotMenu` song actions and context-specific membership actions | Use this master for song-row overflow actions. Extend it when a shared song action is missing; preserve page-context restrictions. |
| Album/playlist/detail overflow | `SoundprintOverlays.kt` primitives plus the relevant screen's action model | Shared visual/menu primitives; screen owns its domain-specific actions | Use the shared dropdown, item and divider primitives. Do not duplicate their visual implementation. Keep actions scoped to the current page/context. |

## 4. Search and input controls

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Search field | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintSearchField.kt` | `SoundprintSearchField` appearance, keyboard action, clear control and compact mode | Use for every standard in-app search field. Only introduce a distinct search control when the interaction is materially different and document why. |
| Search matching | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintSearch.kt` | Shared word-token normalization and AND matching across searchable fields | Use `soundprintSearchMatches` for in-memory filters and `soundprintSearchTokens` for database search. Every query word must be considered; never treat common leading words such as “the”, “a” or “an” as placeholders or stop words. Rank exact and title-prefix song matches before other matches. |
| Input color tokens | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintInputStyles.kt` | Shared theme-aware filled and outlined text-field colors | Use `soundprintOutlinedFieldColors` / `soundprintFilledFieldColors` for applicable Material text fields. |
| Time choices and short tracks | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintOverlays.kt` and `app/src/main/java/digital/anchorstudio/soundprint/SoundprintPreferences.kt` | `SoundprintTimeChoices` renders Crossfade and short-track seconds. `ShortTrackChoices` observes the saved limit in Add music and Settings. | Use `SoundprintImportPreferences` and `isShortTrack` for import and queue decisions. Snapshot the cutoff in queued requests. Preserve unknown durations and existing library entries. |
| Switch | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintSwitch.kt` | `SoundprintSwitch` checked/unchecked visuals and theme colors | Use for standard Soundprint toggles; do not substitute a locally styled switch. |
| Icons and liquid favorite heart | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintIcons.kt` | `SoundprintIcons`, `SoundprintIcon`, shared animated `SoundprintFavoriteIcon` | Use the central icon catalogue and wrapper. Every song favorite state uses the shared liquid-heart animation: red liquid fills on favorite and drains before compact indicators disappear on unfavorite. The lock-screen player must use the same component. |

## Dropdowns (mandatory)

| Component | Path | Responsibility | Rules |
|---|---|---|---|
| Dropdown menu and arrow | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintDropdown.kt` | `SoundprintDropdownMenu` and `SoundprintDropdownArrow`, with no injected branding or header | Every dropdown must use `SoundprintDropdownMenu`; render only the actual menu items and any page-specific content. Never call Material `DropdownMenu` directly. Every dropdown or expand/collapse indicator must use `SoundprintDropdownArrow`; no local chevron icons or text arrows. Searchable choice lists should use an icon that expands `SoundprintSearchField`, not a permanently visible search bar. Directional action buttons (reorder, previous/next line, minimize) are not dropdowns. |

## 5. Artwork and metadata editing

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Artwork picker | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintArtworkPicker.kt` | `SoundprintArtworkPickerDialog`, bundled catalogue and device-image choice flow | Use the same picker wherever users select/change song artwork. Its chooser and catalogue render through the master `SoundprintTab`; extend this picker for new sources/options and do not create another chooser. |
| Artwork catalogue/model | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintArtwork.kt` | Shared artwork catalogue, stable URI helpers and shuffled cycle selection | Use the shared catalogue/data helpers rather than maintaining another list of covers. The music library database persists the remaining cover cycle and known automatic assignment provenance transactionally; allocate only for eligible missing/unusable covers with verified Pro access and Custom artwork enabled. Preserve manual, embedded and ambiguous legacy covers. |
| Audio metadata writer | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintAudioTagWriter.kt` | Metadata and artwork write behavior | Inspect before changing tag writing, copy/overwrite behavior, or embedded artwork. Preserve the guarantee that audio content itself is not re-encoded/altered unless explicitly requested. |
| Audio format conversion | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintAudioFormatConverter.kt` | Source-preserving decode and real WAV, FLAC, MP3 and AAC/M4A encoding | Use for real audio format conversion; never rename extensions as a substitute for encoding. WAV/FLAC are lossless, MP3/AAC are lossy. Conversion always writes a separate destination and never alters the source. |
| Song metadata editor | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintEditSongInfoPanel.kt` | Shared song-info editing flow | Inspect and reuse its established editor patterns when adding metadata fields or entry points. |
| Song selection | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintSongSelection.kt` and `app/src/main/java/digital/anchorstudio/soundprint/SoundprintSelectionControls.kt` | Stable song IDs, explicit selection mode, visible-set operations and shared controls for Songs and playlist additions | Keep selections across filters. Clear keeps selection active. Reconcile with the complete available set and remove only successful actions. Use LocalSongActions for the app lifetime and mutation scope. |
| Batch metadata editor | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintBatchEditSheet.kt` | Multi-selection metadata edits, mixed-value handling, previews, track numbering, find/replace and safe sequential writes | Use the shared `SoundprintTab`, `SoundprintAudioTagWriter` safe overwrite path and `SoundprintNotificationCenter`; artwork is explicitly excluded. |
| Genre inference | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintGenreInference.kt` | Genre suggestions and normalized genre data | Reuse for genre suggestions; do not create another divergent genre list. |

## 6. Feedback, theme and reusable visual language

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Universal notification center | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintNotificationCenter.kt` | Single entry point for in-app success/error/warning/info/loading feedback and Android system-notification channel creation, palette accent, permission-aware dispatch, cancellation and WorkManager `ForegroundInfo` construction | Route every app feedback call through `SoundprintNotificationCenter`. Call `requestOnFirstImport` only from a confirmed user import. Never couple import execution to permission results. System notifications use its channel/post/cancel/accent helpers. WorkManager foreground workers use its `foregroundInfo` helper and let WorkManager's `setForeground` own posting and completion cancellation; do not also post a duplicate notification. Feature-specific builders may supply their own content/progress. |
| In-app notification renderer | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintToast.kt` | Internal `SoundprintToastHost` animated in-app notification presentation, bounded queue, duplicate suppression and loading-to-result replacement; theme-token surface, `SoundprintIcons` per kind, `soundprintSuccessColor()` for success | `SoundprintNotificationHost` in `SoundprintNotificationCenter.kt` mounts this renderer. Feature screens must call only `SoundprintNotificationCenter`; never call the renderer/state object directly. |
| Theme tokens and palette | `app/src/main/java/digital/anchorstudio/soundprint/MainActivity.kt`, `SoundprintPreferences.kt`, and `LockScreenPlayerActivity.kt` | Active palette, dark-theme state, DataStore-backed theme observation and theme tokens consumed by shared components | Before adding colors, inspect the theme/token source and use MaterialTheme/Soundprint tokens. The lock-screen player must observe the same theme settings and use the active palette in both light and dark mode. Do not hard-code screen-specific replacement colors. |
| Shared menu and dialog visuals | `SoundprintOverlays.kt` | Shared rounded surfaces, borders, palette-aware dropdowns and dialog routing | Prefer these primitives over locally recreated surfaces. |
| Linear progress bars | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintLinearProgressIndicator.kt` | `SoundprintLinearProgressIndicator` renders determinate and indeterminate linear progress with no trailing dot. | Use for every in-app linear progress bar. Supply a progress lambda for a known fraction or omit it for indeterminate work. Keep stage labels, animations and completion checks in the owning feature. Never call Material `LinearProgressIndicator` directly outside this master. |
| Import progress card | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintImportProgressUi.kt` | `SoundprintImportProgressBanner` and `SoundprintImportUiProgress`: running, queued and finished import states, active-theme primary colour while working, `soundprintSuccessColor()` green on completion | Use for all music-import progress and results, including device scans and saved locations. User-triggered Custom artwork changes use this card with checked tracks separate from changed covers. Extend the card for new import states rather than drawing a separate progress surface. Reuse `soundprintSuccessColor()` for completed-work accents. |
| TwinSense scan progress card | `app/src/main/java/digital/anchorstudio/soundprint/TwinSenseScanProgressUi.kt` and `TwinSenseFingerprintEngine.kt` | Two persistent progress bars: music scanning/audio fingerprint generation followed by metadata and candidate comparison, with whole-track counts, live decoded-PCM progress and animated green completion checks | Keep the first completed bar visible while the second runs. Basic Scan remains sequential with its deliberate pacing; Advanced Scan uses bounded parallel workers, streams PCM through end of track, caches v4 fingerprints with bounded frame compaction, compares duration-compatible tracks with intro alignment and applies no artificial delay. The bar may advance fractionally while decoding, but the displayed completed-song count remains whole-track accurate. Comparison counts represent candidate pairs actually checked. |

## 7. Playback/navigation and screen-level masters

These are shared behavior owners rather than generic visual widgets. Inspect them before changing the corresponding behavior.

| Master/owner | Source file | Governs |
|---|---|---|
| Main navigation and app-level screen state | `app/src/main/java/digital/anchorstudio/soundprint/MainActivity.kt` | Root navigation, screen state, composition locals, app-wide orchestration, and the root composition coroutine scope shared across tab/Settings/Discover navigation | Use the root `appScope` for app-wide settings, library mutations and their Undo actions so leaving a page cannot cancel them. Keep screen-local scopes for transient UI-only work. Work that must survive process death belongs in WorkManager, not either Compose scope. Use the active library index for Home. Loading must render neither the import card nor library shortcuts. |
| Playback engine | `app/src/main/java/digital/anchorstudio/soundprint/PlaybackEngine.kt` | Playback behavior and engine state, including account-bound Aura activation until explicit close or session end. Now Playing owns only the fullscreen surface. |
| Aura visualization | `app/src/main/java/digital/anchorstudio/soundprint/AuraModeScreen.kt`, `app/src/main/java/digital/anchorstudio/soundprint/AuraVisualSettings.kt` and `app/src/main/java/digital/anchorstudio/soundprint/AuraScene.kt` | Immersive player, visual preferences, transitions and music envelopes | Use SoundprintTab for visual and sound settings. Store the world separately from DSP presets. Keep Now Playing’s animated artwork colours. |
| Aura GPU rendering | `app/src/main/java/digital/anchorstudio/soundprint/AuraSurface.kt`, `app/src/main/java/digital/anchorstudio/soundprint/AuraRenderer.kt` and `app/src/main/assets/aura/` | One lifecycle-bound ES 3 context for all five worlds | Reuse shared contour and particle passes. Render on demand while paused and stop when hidden. Never invoke playback controls from rendering. |
| Aura analysis | `app/src/main/java/digital/anchorstudio/soundprint/AuraAudioAnalysis.kt` and `app/src/main/java/digital/anchorstudio/soundprint/AuraPresets.kt` | Original PCM measurements and stable sound identifiers | Read only the active processor snapshot. Keep analysis for background beat sync when needed. Off means Original sound, not session exit. Use the separate close action. |
| PCM audio processor | `app/src/main/java/digital/anchorstudio/soundprint/AuraOrbitAudioProcessor.kt` | Shared Media3 PCM output chain, ten-band free EQ, Aura spatial processing and active/standby sink consistency | Route EQ and Aura DSP through this processor; do not attach screen-owned Android audio effects or create a parallel PCM chain. Use `SoundprintEqSettings.effective` in the service and player. Per-song Auto-EQ exclusively owns all ten bands, preamp, bass and treble while active. Use flat gains pending a mood, disable manual editing, and restore saved manual settings when switched off. |
| Shared instances | `app/src/main/java/digital/anchorstudio/soundprint/SharedInstances.kt` | Shared app-level instances |
| Listening preferences | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintListeningPreferences.kt` | Persistent listening preferences |
| Listening statistics sync | `app/src/main/java/digital/anchorstudio/soundprint/ListeningStatsSync.kt`, `ListeningStatsUi.kt`, `SoundprintListeningPreferences.kt`, `LibraryManagement.kt`, and `MainActivity.kt` | Account-bound local listening events, per-user WorkManager upload/download, authenticated session ownership, independent cloud-sync opt-out in Listening Stats, and history opt-out handling | Bind the active event owner only from Supabase's authenticated session. Clear it on sign-out; never reassign unowned/offline or another account's queued events. Enqueue a bidirectional sync on sign-in and when history or cloud sync is re-enabled. The Listening Stats Cloud sync toggle pauses only cloud transfer; local history recording remains controlled by Listening history. Keep the `listening_history` table protected by owner-scoped RLS. |
| Telemetry and diagnostics | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintTelemetry.kt` and `cloudflare/telemetry-worker.js` | Explicit opt-in OpenTelemetry tracing, bounded batch export to Cloudflare, anonymous operation timing/status aggregation in Workers Analytics Engine, and a strict allowlist that excludes track metadata, file paths, account data and device identifiers | Default off. Initialize only after the user enables diagnostics; export spans from the SDK batch worker, never from playback/audio callbacks. Disable and shut down the provider immediately when the user opts out. Keep the Cloudflare receiver payload-limited and normalize unknown operation names before storage. |
| Playlist playback presets | `app/src/main/java/digital/anchorstudio/soundprint/PlaylistPlaybackPresets.kt` | Playlist playback preset definitions and persistence |

## 8. Required audit checklist for every task

Before writing code, answer these questions:

- [ ] Have I read `AGENTS.md` and this registry?
- [ ] Have I inspected the complete original target screen and its state/navigation?
- [ ] Have I searched for existing master components and consumers?
- [ ] Have I read the complete source of every relevant master?
- [ ] Am I reusing the master rather than reproducing its UI or behavior?
- [ ] Have I verified that every Pro feature uses the exact shared four-point Soundprint sparkle, that non-entitled gated content is greyed out, that entitled gated features use the shared one-time unlock reveal, and that no star/PRO pill or lock icon/overlay was introduced?
- [ ] If a master needs work, am I extending it and checking all consumers?
- [ ] Have I preserved page-specific action scope, access checks, state, and accessibility?
- [ ] If I introduced a new reusable master, did I update this registry in the same commit?
- [ ] Have I tested and verified the exact commit before reporting completion?

## 9. Intentional presentation exceptions

- Full-screen, time-synchronized karaoke playback in `SoundprintLyricsPanel.kt` uses an immersive edge-to-edge surface rather than the content-sized `SoundprintTab`. This is an intentional playback experience, not a competing standard dialog. Keep its exit behavior, full-screen layout and lyric timing intact; any future shared immersive-surface master must preserve those requirements.
- Android system notifications use platform `Notification` objects because WorkManager foreground services require them. Feature code may build the notification content/progress, but channel creation, accent, posting and cancellation must go through `SoundprintNotificationCenter`.

## 11. Pull-to-refresh and live library updates

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Soundprint pull-to-refresh | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintPullToRefresh.kt` | Shared pull gesture, native circular refresh indicator, short-lived transparent pull hint, animated downward cue, refresh lifecycle and error feedback | Use `SoundprintPullToRefresh` for library surfaces that need a manual refresh gesture. Keep the hint inline and non-obscuring; do not add a refresh button or a competing local gesture implementation. Subscribe library screens to `MusicLibraryManager.artworkRevision` and `metadataRevision` so successful edits/import artwork changes also refresh visible data without requiring a gesture. |

## 10. Registry maintenance

This registry must be updated in the same commit whenever:
- a new shared/master component is introduced;
- a master changes source path or responsibility;
- a master is retired or replaced;
- a new app-wide governor (navigation, theme, access, playback, search, menus, animation, feedback, or persistence) is established.

Do not invent a master path. Confirm it exists in the repository before listing it. If an area has no dedicated master yet, document it as a gap rather than claiming it is governed.


## 12. Background playback, durable work and system notifications

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Media playback service and session | `app/src/main/java/digital/anchorstudio/soundprint/PlaybackEngine.kt` | Media3 `SoundprintPlaybackService`, `MediaSession`, audio focus, becoming-noisy/headphone disconnect handling, Bluetooth/media-button commands, lock-screen metadata, playback notification controls and persisted queue/resume state | Keep playback owned by the service, never by an Activity or Compose screen. Route UI, system UI, Bluetooth and wired headset controls through the same MediaSession/MediaController. Preserve queue snapshots and resume confirmation behavior. |
| Durable music import | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintMusicImportWorker.kt` and `SoundprintImportNotifications.kt` | WorkManager-backed imports, progress, retries, persisted requests and import notifications | Imports must not be tied to screen or Activity coroutine scopes. Persist SAF permissions and import request data before enqueueing work. Keep progress/result notification dispatch on `SoundprintNotificationCenter`. |
| Durable TwinSense scan | `app/src/main/java/digital/anchorstudio/soundprint/TwinSenseScanWorker.kt` and `app/src/main/java/digital/anchorstudio/soundprint/TwinSenseDropdown.kt` | Unique WorkManager scan, progress and completion delivery for basic and advanced duplicate scans | Only the worker runs the existing scanner. The controller observes work and loads published SQLite results. Use separate foreground and completion IDs. A result tap opens TwinSense on Songs. `TwinSenseScanCompletion` tracks the unread successful run. Use `SoundprintScanMark` on the Songs entry until the tab opens or the entry has been visible for seven continuous seconds in the foreground. |
| Full-song CLAP2 analysis | `app/src/main/java/digital/anchorstudio/soundprint/ClapOnnxEngine.kt` and `app/src/main/java/digital/anchorstudio/soundprint/ClapTrackAccumulator.kt` | Stream through decoder EOS and pool normalized window vectors by real sample count for all 17 choices. Keep per-track mean and peak vocal evidence. | Save results only after a complete decode. Reuse only source-matched full-song vectors with their evidence. Manual corrections govern mood matches independently of audio coverage. Use `clapInstrumentalScore` for instrumental filtering. |
| CLAP resource scheduling | `app/src/main/java/digital/anchorstudio/soundprint/ClapScanResources.kt`, `app/src/main/java/digital/anchorstudio/soundprint/ClapScanPolicy.kt` and `app/src/main/java/digital/anchorstudio/soundprint/SoundprintLimits.kt` | Read battery, playback, Aura and heat signals. Pace each window and configure ONNX threads between tracks. | Take the heavy audio permit before scan and decoder permits. TwinSense Advanced owns it for the run. CLAP yields between tracks and retries through WorkManager without marking songs failed. Use the existing foreground notification for per-request charging-only and measured ETA. Discover and the worker share the power monitor. Pause until five continuous minutes on power, restart the timer on disconnect and preserve completed profiles. Cancel leaves the scan manually paused. |
| Unfinished CLAP windows | `app/src/main/java/digital/anchorstudio/soundprint/ClapWindowCache.kt` | Reuse verified float vectors after interruption in the private cache directory. | Decode from the beginning to preserve resampling phase. Check model, source, ordinal, PCM and vector integrity before reuse. Recompute vocal evidence and pool in source order. Discard after full analysis and clear on analysis or library erasure. |
| Durable CLAP mood scan | `app/src/main/java/digital/anchorstudio/soundprint/ClapMoodScanWorker.kt` and `ClapDiscoverUi.kt` (`ClapLibraryScanner`) | WorkManager-backed offline mood scans, foreground progress, resumable per-track checkpoints, cancellation, truthful run lifecycle, one-time result notifications and UI observation after recreation | UI screens enqueue/observe/cancel the unique WorkManager job; only the worker owns the scan lifetime. Commit each completed track profile immediately so retries/process death skip completed work. A mood selection is not a scan; only a run with an actual scan-start timestamp may emit completion feedback. Dispatch in-app results while foregrounded and Android result notifications while backgrounded. Never move long scans back into a screen-owned coroutine. |
| Time-Based Intelligence and Personal Routine Intelligence | `SoundprintTimeAwareIntelligence.kt` and `SoundprintIntelligenceRecommendationActivity.kt` | On-device time-of-day candidate selection, routine learning from timestamped listening history plus CLAP profiles, private recommendation presets, Android nudges and direct recommendation playback/save | Respect `SoundprintListeningPreferences.musicRecommendationsEnabled` and listening-history opt-out. Only use source-validated scanned tracks with strong CLAP matches; require repeated multi-day evidence before personal routine recommendations. Resolve account access before reading the immutable, ordered snapshot by notification ID. Private presets stay in the intelligence preference store and never enter managed playlists until the user taps Save playlist. Route nudges to a compact persistent fallback in the shared notification host (store only the pending ID and resolve the account-bound mix on display and tap) while SoundPrint is foregrounded and to an Android notification while backgrounded; suppress nudges while music is actively playing and keep periodic evaluation in WorkManager. |
| Notification glyphs | `app/src/main/res/drawable/ic_notification_soundprint.xml` and `ic_notification_close.xml` | Monochrome SoundPrint S status/notification glyph and player-card close action | Use the SoundPrint S glyph for app-owned progress and playback notifications. Use the close glyph only for the MediaSession stop/close control. Do not use a generic download icon as the app identity. |

Android may stop ordinary app processes while WorkManager and a foreground media service continue under system lifecycle rules. A user force-stop is an OS-level hard stop: Android defers scheduled work until the user launches the app again. Never promise background work can run through force-stop.

## 13. Discover mood selection

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Mood tiles and Moment rows | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintMoodTiles.kt` | `SoundprintMoodTile` (compact selectable mood button) and `SoundprintMomentRow` (compact full-width activity row with icon, description and checkbox-style selection): palette-aware selected/unselected fill, outline and content colours, animated state change, radio-button semantics | Use for any "pick one mood or situation" control. Pass a Lucide icon from `SoundprintIcons`. Do not draw local tile or chip imitations; extend these two composables for new states. |
| Discover choices | `app/src/main/java/digital/anchorstudio/soundprint/DiscoverMoodGroups.kt` | `discoverMainMoods`, `discoverMoments` and the instrumental filter: the nine moods and eight Moments, each mapped one-to-one to its own regenerated, normalized CLAP2 text embedding. Pure data, no resources; `clapMoodMatchScore` is the shared scoring contract | Add or change a curated choice here. Every choice ID must exist in `SoundprintMood`; `DiscoverMoodGroupsTest` enforces the exact 9+8 catalogue. Icons for the choices live in `ClapDiscoverUi.kt` and come from `SoundprintIcons`. |

## 14. Offline music rediscovery

| Master | Source file | Governs | Required usage |
|---|---|---|---|
| Rediscovery candidate engine and Home banner | `app/src/main/java/digital/anchorstudio/soundprint/SoundprintRediscoveryEngine.kt`, `MainActivity.kt`, and `SoundprintListeningPreferences.kt` | Local candidate eligibility, 90-day minimum library age and production listening lookback, debug preview mode, all-mood/moment participation, meaningful-listening completion threshold, reusable `SoundprintRediscoveryCard`, and the user-facing Music rediscovery Settings toggle | Home renders the shared card immediately below its header after a completed local music import. Keep candidate selection independent of presentation, never filter to Focus alone, and never start playback automatically. Persist sessions, daily display/dismissal and listening progress in `LibraryManagementDatabase`; count only meaningful listening, never skips. The Settings toggle persists `KEY_REDISCOVERY_ENABLED` locally (enabled by default) and Home must observe it and hide/stop presenting the card immediately when disabled. Both builds enforce the age window unless preview mode is explicitly enabled. Use the latest play across track metadata and listening stats. |

## Processing limits and durable scan results

- `app/src/main/java/digital/anchorstudio/soundprint/SoundprintLimits.kt` shares four scan permits, two heavy decoder permits and four network permits across participating operations in the process. Acquire a scan permit before a decoder permit. Keyset queries default to 100 rows and accept at most 500. Retain at most 500 detailed errors alongside independent failure counts.
- `BoundedZipReader.java` applies the existing 1,000-entry import limit, 250 MiB single-audio limit and 500 MiB archive budget to actual expanded bytes. Directory and unsupported entries consume these same budgets. Read until EOF or rejection before advancing.
- The scalar account endpoints accept a response body of at most 16 KiB. The ordinary network deadline is 30 seconds. The music download worker uses 15-second connection and 30-second read timeouts, with an overall ten-minute attempt window for files up to 250 MiB. The shared retry helper permits three attempts for transient connection failures on replay-safe operations. Its two jittered waits are 250–499 ms and 500–999 ms.
- `TwinSenseCandidates.java` walks index pages. `TwinSenseStore.kt` owns SQLite staging and published matches. Read additional pages to reach later matches. The candidate stress fixture exercises 10,000 and 50,000 tracks with a 16 MiB Java heap. That heap setting applies to the fixture alone. Its main method also times the Advanced duration index. Debug Advanced scans log aggregate index, count and comparison/publication times under TwinSense without track identifiers.

## 15. Guided mood scans, result taps and vinyl cueing

- `Modifier.containVerticalScroll()` in `app/src/main/java/digital/anchorstudio/soundprint/SoundprintLyricsPanel.kt` keeps vertical drags and flings inside the lyric lines and Discover analysis list. Apply only to the list viewport, leaving surrounding controls and panel margins scrollable with the page.

- `app/src/main/java/digital/anchorstudio/soundprint/ClapScanProgressUi.kt` owns the shared Discover, player and Settings scan controls. Read the worker state from `ClapScanWorkflow.kt` and use `ClapLibraryScanner` for all operations. Only an explicit device scan may expand the user's selected library.
- Discover loads the selected library automatically. `app/src/main/java/digital/anchorstudio/soundprint/ClapScanProgressUi.kt` shows the active stage inline. Report local verification bytes and actual initialization steps. Find by mood reads saved matches directly and uses the same worker for pending audio. Preserve explicit pauses. `ClapModelManager` in `ClapMoodIntelligence.kt` reads the install-time Play split or standalone debug asset, verifies SHA-256 and passes the mapped buffer or temporary file to `ClapOnnxEngine.kt`. Never fetch a separate model at runtime. Only a validated ONNX session or an embedding-only plan can enter audio analysis. Keep saved matches usable while work continues.
- `app/src/main/java/digital/anchorstudio/soundprint/ClapAnalysisQueue.kt` orders pending IDs from the library title index. `app/src/main/java/digital/anchorstudio/soundprint/ClapScanPriorities.kt` persists assignments across the UI and worker. Re-read priorities between songs. Apply High, explicit Normal, untouched A–Z, then Low, preserving assignment order within each manual group. Pin the active song outside the waiting list with `splitScanQueue`. Search changes only the visible list. Keep the search field inside the bounded Discover queue. VibeBlenderUi.kt uses SoundprintTab for the dedicated Blender surface.
- `app/src/main/java/digital/anchorstudio/soundprint/TwinSenseScanProgressUi.kt` exposes `SoundprintScanMark` for animated stage progress and completion in both scanners.
- `app/src/main/java/digital/anchorstudio/soundprint/SoundprintNotificationCenter.kt` creates and consumes immutable native result intents. Route them through MainActivity on launch and reuse. Read job details from WorkManager.
- `app/src/main/java/digital/anchorstudio/soundprint/SoundprintTurntable.kt` and `app/src/main/java/digital/anchorstudio/soundprint/TonearmMotion.kt` coordinate vinyl cueing with the Media3 controller. Use the same arm for touch and player controls.

## Input focus and playback timing

- Apply `Modifier.clearOutsideInputFocus()` from `app/src/main/java/digital/anchorstudio/soundprint/SoundprintInputStyles.kt` once per editing window. MainActivity and SoundprintTab already install it. Leave individual field gestures and keyboard actions intact.
- `TrackArtwork` in `app/src/main/java/digital/anchorstudio/soundprint/SoundprintNowPlayingScreen.kt` renders sampled session bytes and URI covers. Pass the matching URI with session bytes to preserve custom cover gating.
- `app/src/main/java/digital/anchorstudio/soundprint/SoundprintLyricsPanel.kt` samples the attached player for timed lyrics. Apply scroll anticipation only to the viewport.
- Settings alone owns suggestions and committed queries. `app/src/main/java/digital/anchorstudio/soundprint/MainActivity.kt` uses the existing Settings index for suggestions and navigation. `SettingsSearchHistory` in `app/src/main/java/digital/anchorstudio/soundprint/SoundprintPreferences.kt` keeps the last three terms locally. Keep the shared search field free of history.

## Privacy and data

- `app/src/main/java/digital/anchorstudio/soundprint/SoundprintManageDataScreen.kt` owns the selection, review and confirmation flow for Privacy and data. Device-only selections work signed out and offline. Require a fresh email code only when a selection includes account data. Both Settings and Account use the same screen. Account deletion remains separate.
- `app/src/main/java/digital/anchorstudio/soundprint/SoundprintDataPrivacy.kt` owns the data category keys, authenticated manage-data calls and account-scoped reset markers. History and routine sync must reconcile these markers before uploading. Reuse MusicLibraryManager and ClapLibraryScanner for local cleanup.
