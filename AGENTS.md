# Soundprint Repository Instructions

These instructions apply to every task in this repository.

## Mandatory first step: read the master registry

Before implementing, editing, copying, or redesigning any screen or feature, read:

- `docs/MASTER_COMPONENTS.md`

That document is the authoritative index of Soundprint's shared/master components and their source files. Follow its reuse rules.

## Master components are mandatory

1. Inspect the complete implementation of every relevant master component before changing a consumer.
2. Search for existing consumers and usage patterns before writing new UI.
3. Reuse the existing master component. Do not recreate its appearance, interaction, animation, state, or behavior locally.
4. If a master needs a capability it does not yet have, extend the master and update affected consumers rather than creating a parallel implementation.
5. Do not replace a master with Material defaults, one-off Compose UI, copied styling, or a new helper that duplicates its responsibility.
6. If no suitable master exists, explain that clearly and propose a reusable master before adding one. Do not silently create a one-off substitute.
7. When a new reusable governor/master is introduced, add it to `docs/MASTER_COMPONENTS.md` in the same change, including its exact path, responsibility, and usage rules.

## Mandatory universal UI governors

- Standard tabs, sheets and dialogs must use `SoundprintTab` (or its compatibility wrappers `SoundprintDialog` / `SoundprintAlertTab`). Do not add a custom standard dialog surface. An intentional immersive full-screen playback experience is documented in the master registry.
- Use the exact shared `ProFeatureBadge` wherever a feature is Pro. It is the original four-pointed Soundprint sparkle: four sharp curved arms, theme-primary fill, and a champagne-gold `#E2BE68` outline. Render the 16 dp sparkle alone for non-entitled users; never add a star glyph, a `PRO` pill, or adjacent `PRO` text as a replacement marker. Every Pro feature must use this shared marker, not a local imitation. `ProFeatureGate` must grey non-entitled feature content (alpha 0.42) and provide the upgrade click target. For entitled users, every gated Pro feature must use the shared `SoundprintProUnlockReveal` master, which plays once when that feature first becomes visible for that account. Keep the sparkle badge itself static; the reveal animation belongs to the feature surface.
- Preserve verified Pro entitlement checks at the action/controller/data boundary. Removing lock visuals does not remove security or Pro access enforcement.
- Every in-app success, error, warning, info or loading message must go through `SoundprintNotificationCenter`. Do not call the toast renderer directly or create local toast/snackbar styles.
- Every Android system notification must use `SoundprintNotificationCenter` for channel creation, accent color, dispatch and cancellation. Feature-specific notification builders may supply only their content and progress details.
- Artwork selection must reuse `SoundprintArtworkPickerDialog`, which already combines the SoundPrint catalogue and Android gallery/file picker inside `SoundprintTab`.

## Explicit visual prohibition

- No lock glyphs (including emoji), lock icons, lock overlays, or lock badges may appear anywhere in Soundprint. The original static Soundprint Pro sparkle is required on Pro features, non-entitled gated content must remain visibly greyed out, and entitled gated features must use the shared one-time unlock reveal.
- Do not add a replacement lock or a competing Pro marker under another name. Keep entitlement enforcement at the relevant action/controller/data layer as well as the shared UI gate. Do not replace, restyle, or omit the shared sparkle at individual call sites.
- Do not alter unrelated screens while applying shared architecture. In particular, preserve the complete Songs page and all of its existing actions, selection, sorting, Recycle Bin access, and navigation unless the user explicitly requests a Songs-page change.

## Required implementation workflow

Before coding:
- Read this file and `docs/MASTER_COMPONENTS.md`.
- Inspect the complete original target screen and all relevant state/navigation logic.
- Inspect the complete master component implementations and representative call sites.
- Identify every shared component governing the requested behavior.

During implementation:
- Preserve all existing sections, functionality, state, navigation, styling, animations, accessibility, and edge cases unless the request explicitly changes them.
- Prefer extending shared components over adding duplicate implementations.
- Keep verified Pro entitlement enforcement at action/controller/data boundaries. The shared Pro gate provides consistent greyed-out presentation and an upgrade entry point; neither the sparkle nor dimming is a substitute for authorization.
- Do not silently substitute partial pages or reduced functionality.

Before reporting completion:
- Run the relevant tests and Android build.
- Inspect the resulting GitHub Actions run and confirm it belongs to the exact commit being reported.
- Report failures or pending checks honestly. Never claim a build passed without verified success.

## Git workflow

- Push implementation commits directly to `main`.
- Do not create or build on pull requests unless the user explicitly changes this instruction.
- Inspect current branch/file state before writing. Do not overwrite concurrent changes.
