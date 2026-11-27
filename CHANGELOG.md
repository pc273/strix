# Strix changelog

## 0.7.7 — V7.7

- Separate TV search browsing from keyboard editing and remove the redundant Done button.
- Display a stack indicator and known source count for explicitly merged channels; mobile discovery also marks grouped matches without resolving streams.
- Restore favourite stars on mobile and TV; add TV channel options for groups, remote numbers and explicit source merging.
- Use a mobile-only live QR scanner and report actionable pairing and backup errors without exposing credentials.
- Preserve release signing and backup encryption format.


## 0.7.6 — Unified Sources

- Normalize channel names and catalogue prefixes.
- Treat HD and FHD as equivalent.
- Preserve language and other resolution differences.
- Fix merging of combined sources.
- Add manual source and stream selection.
- Retain lazy playback and existing APK signing.

## 0.7.5 — V7.5

- Sign both official release APKs using a persistent repository-managed key; verify both APK signing certificates against a pinned SHA-256 fingerprint before publication.
- Fail closed on missing or mismatched signing credentials. Local and ordinary CI builds remain debug-signed test builds.
- Existing debug-signed installations may require a one-time configuration backup, uninstall and reinstall. Later official releases can update in place when the same key and application IDs are retained.

## 0.7.4 — V7.4

- Mobile: explicit TV startup group selection and explanation of fullscreen behavior.
- Mobile Discover: split action rows, provider filter, grouped duplicate addon entries with an option to reveal individual entries.
- Mobile groups: user-triggered Find & merge alternatives for favourites and custom groups; review uncertain matches, select candidates, and undo the last merge while on the screen.
- Protect existing group membership, favourites, channel numbers, source assignments and primary channels during bulk matching. Keep existing source and sync format.
- Matching uses conservative name normalization and EPG identifiers where available; catalogue queries use bounded concurrency and the existing short-lived cache. No background scans or stream probes.
- Display the installed version in mobile and TV settings. Both apps use one version file; verified upgrade builds can publish both APKs as GitHub release assets.

## Earlier milestones

- V7.3: grouped addon fallback entries, duplicate stream-attempt suppression.
- V7.2: mobile playback and configuration improvements.
- V7: optimized build and playback configuration.
