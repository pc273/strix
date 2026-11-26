# Strix changelog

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
