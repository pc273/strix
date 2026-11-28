# Working on Strix

## Product priorities

- Optimize for the Tata Play Binge+ class of Android TV box with 2 GB RAM, two CPU cores, and system apps competing for resources. Keep tuning, remote input, and channel-list focus responsive on this hardware.
- Keep fullscreen startup immediate. Start tuning the saved channel or startup group using targeted lookups. Load the channel list on demand or after playback is stable. Keep channel stepping and number entry independent of list loading.
- Keep mixed IPTV and addon playback lazy. A working IPTV primary should play without resolving its addon backups or fetching addon catalogues. Discover and resolve addon streams when the user asks or playback reaches that fallback.
- Use readable layouts, clear remote focus, and inexpensive visual effects. Keep app-wide settings separate from channel options.
- Design for each input method. On TV, check D-pad focus, Back, channel numbers, and the dedicated channel buttons. Keep OK for programme info during playback and retry when a channel is unavailable. Keep text fields quiet until the user starts editing. On mobile, use native pickers and input affordances.
- Keep direct setup usable on TV and phone sync optional. Start the pairing server when the user chooses the pairing flow.

## Where changes belong

| Area | Ownership |
| --- | --- |
| `app`, `app-mobile` | App entry points and navigation. Keep phone-specific screens in `app-mobile`. |
| `feature/channels`, `feature/onboarding`, `feature/epg` | TV screens, their ViewModels, and feature-specific behavior. |
| `core/model`, `core/domain`, `core/common` | Pure Kotlin models, contracts, and shared utilities. |
| `core/data`, `core/database`, `core/network` | Repositories and sync, Room and FTS, and network clients and parsers, respectively. |
| `core/player`, `core/designsystem` | Shared Media3 playback policy and reusable TV UI and focus behavior, respectively. |
| `build-logic`, `gradle/libs.versions.toml` | Gradle conventions and dependency versions. |

- Prefer repository contracts for new data access. Put channel matching, source selection, and other shared rules in the owning core module so TV and mobile stay consistent.
- Reuse existing code and tests before introducing a new abstraction, dependency, or module. Keep structural decisions in [the ADRs](docs/adr/). Extract cohesive logic when it helps the change, and keep unrelated reorganizing out of the diff.
- Follow local Kotlin style and [.editorconfig](.editorconfig). Keep composables rendering state and forwarding events, and keep Android-free logic in the pure Kotlin modules.

## Performance and reliability

- Keep I/O, parsing, and expensive transforms off the main thread. Tie work to its owner and propagate coroutine cancellation. Avoid work on each scroll, focus, or recomposition event.
- Use Paging, batched lookups, and streaming parsers for large catalogues and guides. Set practical bounds on batches, network concurrency, caches, and retries. Reuse the player and its surface across preview and fullscreen, and size artwork for the slot where it appears.
- Keep healthy playback and normal channel changes on the fast path. Scope recovery to the affected channel, defer it while the app is in the background, and respect intentional pause. Diagnose the first failure separately from recovery after it.
- Preserve favourites, groups, channel numbers, fallback order, and startup selection across import, update, and sync. Validate before writing, keep related database changes transactional, and exercise older backups when changing their format or defaults.
- Treat provider data and configuration imports as untrusted. Keep request headers scoped to their intended destination. Use synthetic fixtures and keep URLs containing credentials, pairing tokens, backups, and signing keys out of Git, logs, and screenshots.

## Verification

Use the Gradle wrapper with JDK 17 and Android SDK platform 36 to match [CI](.github/workflows/ci.yml). Start with checks for the affected modules, then run the CI commands for shared changes or release preparation.

```sh
./gradlew testDebugUnitTest :core:common:test :core:model:test
./gradlew :app:assembleRelease :app-mobile:assembleRelease
```

- Add focused regression coverage for behavior the existing suite misses. Use the relevant module's `ktlintCheck` and `detekt` tasks when changing Kotlin. Match the checks to the scope of the change.
- For a bug, reproduce the reported sequence when possible and trace the first failure before choosing a fix. Check the relevant code paths, lifecycle events, requests, or timings. Verify the original sequence again after the fix. If the trigger is still unknown, state what was reproduced and what evidence is missing.
- Verify TV behavior with remote input. For playback and navigation changes, cover the relevant sequence from cold launch, channel stepping or number entry, Back and focus restore, standby and return, or a failed source becoming available again.
- For intermittent playback failures, use `adb logcat -d -s StrixPlayback:W` on an emulator or a device with ADB. Prefer temporary or debug-only instrumentation for investigations. A simulated provider failure can verify recovery and still leave the original device failure unconfirmed.
- For performance changes, compare builds on the same device or AVD with the same playlist and network conditions. Use the [startup benchmark](.github/workflows/benchmark.yml) and [controlled playback fixture](.github/workflows/benchmark-playback.yml) where applicable.
- Measure what the change affects. For tuning, capture first picture and time to stable playback. For repeated channel changes, capture switch latency and stalls. For memory claims, record process PSS at comparable stages. Report the build, conditions, sample count, and what still needs checking on physical hardware.

## Commits and releases

- Keep commits small and buildable. Group one coherent behavior change with its related tests and documentation. Use Conventional Commits such as `fix(player): retry the last channel after wake` or `perf(addons): defer stream resolution until fallback`.
- Review the staged diff. Keep unrelated working changes, formatting churn, and generated output out of the commit. Split independent fixes, refactors, and release metadata into their own commits.
- Add user-facing features, fixes, and performance changes to **Unreleased** in [CHANGELOG.md](CHANGELOG.md) as they land. Keep entries about the behavior users will see.
- When preparing a release, move the relevant **Unreleased** entries into a matching version section and update both fields in the shared `version.properties` in the same release commit. A version bump pushed to the default branch triggers the [signed release workflow](.github/workflows/release.yml). Preserve application IDs and signing for in-place upgrades.
- See [CONTRIBUTING.md](CONTRIBUTING.md) for the public contribution workflow.
