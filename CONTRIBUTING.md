# Contributing to Strix

Thanks for your interest! Strix targets **low-RAM Android TV** hardware, so
performance and a clean architecture are first-class review criteria, not
afterthoughts.

See [AGENTS.md](AGENTS.md) for the low-resource TV priorities, module ownership,
and verification guidance.

## Ground rules

- **Language:** Kotlin only. No NDK / C++ / Rust.
- **Architecture:** Clean Architecture (domain / data / presentation), MVI for
  presentation. Pure Kotlin `domain` owns repository interfaces and `data`
  implements them. Prefer those interfaces for new data access from features.
- **Performance is a feature.** Avoid allocations in hot paths (scroll, zapping,
  player callbacks). Never load a full playlist into memory. Justify any new
  heavy dependency.

## Workflow

1. **One issue per unit of work.** Find or open an issue first.
2. **Branch** off the default branch with a short-lived feature branch:
   `feat/channels-paging`, `fix/player-leak`, `docs/adr-0007`.
3. **Commit** using [Conventional Commits](https://www.conventionalcommits.org/):
   - `feat(channels): add paged channel list`
   - `fix(player): release ExoPlayer on onStop`
   - `docs(adr): 0007 FTS vs custom search index`
   - `chore(ci): cache Gradle dependencies`
   Scopes usually match a module (`channels`, `player`, `network`, `onboarding`…).
4. **Open a small, focused PR** — one concern each — linked to its issue
   (`Closes #123`).

## Definition of Done

A change is done when it:

- compiles (`./gradlew :module:assembleDebug`),
- is unit-tested where it carries logic,
- passes static analysis (`./gradlew ktlintCheck detekt`),
- is documented (README / ADR if it introduces a decision).

## Architectural decisions

Anything structural (new module, dependency swap, cross-cutting policy) needs an
**ADR** in [`docs/adr/`](docs/adr/), [MADR](https://adr.github.io/madr/) format,
numbered sequentially. Commit it under the `docs(adr):` scope. Open a discussion
in the issue before large pivots.

## Code style

- Run the relevant lint and static-analysis tasks locally before pushing. CI
  runs Android unit tests plus the `core:common` and `core:model` JVM suites and
  assembles both APKs.
- Prefer constructor injection. Keep interfaces small and focused (ISP).
- Compose: stable/immutable state, stable list `key`s, heavy work in `remember`
  or the ViewModel — never in composition.

Never include playlist credentials, private addon URLs, APK signing keys, or local backups in a commit. Submit source changes directly rather than generated patch files.
