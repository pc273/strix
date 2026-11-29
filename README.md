<div align="center">

# Strix

**Lightweight live TV for Android TV and Android phones.**

[![CI](https://github.com/pc273/strix/actions/workflows/ci.yml/badge.svg)](https://github.com/pc273/strix/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/pc273/strix)](https://github.com/pc273/strix/releases/latest)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF.svg?logo=kotlin)](https://kotlinlang.org)
[![Android TV](https://img.shields.io/badge/Android%20TV-API%2026%2B-3DDC84.svg?logo=android)](https://developer.android.com/tv)

</div>

> This fork of [isnow-git/strix](https://github.com/isnow-git/strix) preserves upstream architecture and attribution. See [the changelog](CHANGELOG.md) for fork-specific changes. Device performance depends on hardware and sources.

Strix combines IPTV playlists and Stremio-compatible live TV addons in one player, with a focus on responsive remote navigation and resource-conscious playback on Android TV. The mobile app doubles as a player and a configuration companion.

## Download and install

Get the APKs from [Releases → Latest](https://github.com/pc273/strix/releases/latest) once the first signed release has been published.

| App | Release asset | Purpose |
| --- | --- | --- |
| Android TV | `Strix-Live-TV-<version>.apk` | D-pad navigation, numeric channel switching and fullscreen live TV |
| Android phone | `Strix-Live-Mobile-<version>.apk` | Live playback, channel management and TV configuration |

Android 8.0 (API 26) or newer is required. Sideload the appropriate APK and add your own sources. For updates, use APKs signed with the same release key. Back up your configuration before migrating from an old debug-signed build.

## Features

### Live TV and sources

- M3U/M3U8 playlists, Xtream Codes and Stremio-compatible live TV addons.
- Group quality variants, keep time-shifted channels distinct and combine alternative sources under one logical channel.
- Automatic playback failover, configurable fallback order and on-demand stream resolution.
- Smart bulk source matching with candidate review and undo, plus grouped addon results.
- XMLTV / Xtream programme guide, channel search and custom groups.

### Android TV

- Remote number keypad with custom channel numbers, favourites and cyclic navigation.
- Direct fullscreen startup with a selectable startup group.
- D-pad-first Compose TV interface and storage/cache management.
- Enter source links directly on the TV or choose phone setup when you need it.
- Press Right from a channel row to open Menu. Back returns to that row, and Back again leaves the app.
- Use **Settings → Home lists** on TV or mobile to show or hide All channels and Favourites.

### Android mobile

- Live TV playback, channel and group management, bulk editing and source discovery.
- Local QR pairing and encrypted configuration transfer to/from the TV.
- Password-protected configuration backup and restore.

## Getting started

1. Open **Enter links on TV** to add M3U or live addon URLs directly. Use **Enter Xtream login** on the TV for a provider username and password, or configure the source on your phone and use encrypted sync. The optional phone browser form is for public links on your home network. Enter private playlist or addon URLs directly on the TV or in the mobile app.
2. Organize channels into a custom group, assign numbers and optionally add fallback sources.
3. If you configured sources in the mobile app, pair your TV and phone on the same local network and sync the configuration.
4. Choose the TV startup group and fullscreen preference for convenient remote-first playback.

Strix does not include playlists, subscriptions or channels. Use sources you are authorized to access. Addon availability, playback and recovery times depend on the provider and device.

## Tech stack

| Concern        | Choice                                            |
| -------------- | ------------------------------------------------- |
| Language       | Kotlin 2.2 (no NDK - hardware decode via MediaCodec) |
| Build          | AGP 8.13, Gradle convention plugins, version catalog |
| UI             | Jetpack Compose for TV (`tv-material`)            |
| Player         | Media3 / ExoPlayer (custom `LoadControl` + ABR)  |
| HTTP           | OkHttp (connection pooling, retry + backoff, circuit breaker) |
| Persistence    | Room over SQLite (+ FTS)                          |
| Paging         | Paging 3                                          |
| Images         | Coil 3 (downsampled to display size)             |
| Serialization  | kotlinx.serialization (streamed JSON)            |
| DI             | Hilt (codegen, zero runtime reflection)          |
| Onboarding     | NanoHTTPD (embedded LAN server), ZXing (QR)      |
| Credentials    | `androidx.security.crypto` (encrypted at rest)   |
| Min / Target   | `minSdk 26` · `compile`/`targetSdk 36` · JVM 17  |

## Architecture

Clean Architecture, **MVI** for presentation, **multi-module Gradle monorepo**.
`:core:domain` is pure Kotlin and owns the repository interfaces. `:core:data`
implements them over Room and the network. Feature modules use those contracts
alongside shared services such as the player and design system. Hilt wires the
implementations.

```
:app                  wiring, navigation, start-route gate, global theme
:app-mobile           mobile playback, configuration, pairing and discovery

:core:model           pure-Kotlin domain models, quality parser, classifier
:core:common          StrixResult, StrixError, DispatcherProvider
:core:domain          repository + onboarding interfaces (no Android)
:core:database        Room entities, DAOs, FTS search, mappers
:core:network         OkHttp client, streaming M3U + XMLTV parsers,
                      Xtream client + offline iptv-org categories, retry / backoff / circuit breaker
:core:data            repository impls, streaming PlaylistImporter, secure store
:core:player          Media3 wrapper, TV-tuned LoadControl + ABR config
:core:designsystem    Compose TV theme, glass surfaces, D-pad focus, image cache

:feature:channels     channel grid, search, category rail, quality select,
                      keypad zap, in-place fullscreen player + overlay
:feature:onboarding   QR + embedded LAN server, single-use TTL token
:feature:epg          program-guide timeline
```

Module configuration is centralised in [`build-logic/`](build-logic/) convention
plugins (`strix.android.application`, `strix.android.library`,
`strix.android.compose`, `strix.android.hilt`, `strix.kotlin.library`) so each
module's `build.gradle.kts` stays a few lines. SDK levels and the JVM target are
single-sourced in one extension.

## Performance principles

Streaming M3U / XMLTV parse (O(1) memory) → batched Room writes · bundled iptv-org
category lookup (offline, under 1 MiB) · channel name cleanup,
quality parse and category classification run **once at import**, never on a
scroll path · flat, `@Immutable` `Channel` model with stable list keys · paged TV and phone catalogues · Coil downsampled to display size with an LRU cache sized from
`ActivityManager.memoryClass` · ExoPlayer paused offscreen and released with its owner · custom
`LoadControl` tuned for low TV RAM · OkHttp connection pooling · retry with
exponential backoff + jitter · circuit breaker for dead channels · debounced +
`collectLatest` zapping · R8 full mode in release.
See [ADR-0002](docs/adr/0002-clean-architecture-and-mvi.md).

## Build & run

Requirements: JDK 17+, Android SDK with `platform 36` and a recent build-tools.

```bash
# Build both debug APKs
./gradlew :app:assembleDebug :app-mobile:assembleDebug

# Install to a connected Android TV / emulator
./gradlew :app:installDebug

# Unit tests as run by CI
./gradlew testDebugUnitTest :core:common:test :core:model:test

# Static analysis
./gradlew ktlintCheck detekt
```

### Testing on a real TV over ADB Wi-Fi

```bash
# (one-time, with the TV on USB or via its on-screen pairing)
adb tcpip 5555
adb connect <tv-ip>:5555
./gradlew :app:installDebug
```

### Emulator

Use an **Android TV (1080p)** AVD on API 30+ to exercise the D-pad focus model.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for the contribution workflow and
[AGENTS.md](AGENTS.md) for low-resource TV priorities and verification guidance.
Architectural decisions are recorded as ADRs in [`docs/adr/`](docs/adr/).

## License

[Apache License 2.0](LICENSE).

## Downloads and version history

Download the TV and mobile APKs from this repository's [latest release](../../releases/latest). See [all releases](../../releases) and the [changelog](CHANGELOG.md). The installed version is visible in Settings on either device. Both apps use `version.properties` for versioning.

### Official APK signing

Official Releases use a persistent PKCS#12 signing key configured via repository Secrets.
Use only the APKs under Releases for normal updates; regular CI artifacts are test builds
and may have a different signing certificate. Back up the configuration before moving
from an old debug-signed APK. Never commit or lose the signing key.


### Building official releases

Commit source changes directly; no upgrade patch workflow is required. Update `version.properties` and add a corresponding version section to `CHANGELOG.md`. Run **Release signed APKs** from the repository default branch. The workflow requires `STRIX_KEYSTORE_BASE64` and `STRIX_KEYSTORE_PASSWORD` secrets and the `STRIX_CERT_SHA256` repository variable. Use the existing signing key for all releases; never commit credentials. Pull requests and ordinary CI use test signing only.

The fork history was reconstructed from saved development milestones. Commits are grouped by logical changes rather than original upload events; individual intermediate builds have not been certified.
