# Strix V7 cumulative maintenance preview

Includes V4, V5 and V6. Choose the upgrade archive matching the **committed** repository source (V3, V5 or V6). Extract into an empty directory. Upload `strix-upgrade.patch` into repository root and `apply-strix-upgrade.yml` into `.github/workflows/`. Run a new workflow, not a rerun of an older commit. Preserve a working APK and configuration backup, and use compatible signing keys.

## Storage management

TV Menu > Storage management; Mobile Settings > Storage management. Both show local channel count, cached EPG entry count, combined Room database and journal file sizes, and Coil disk cache usage/limit. No whole-database scans on startup. Clear image memory and disk caches through Coil; clear downloaded EPG rows and now/next cache under the existing refresh lock. Confirm before clearing. Neither action deletes preferences, playlist credentials, groups, remote numbers, source mappings or favourites. Active image requests or later guide refreshes can refill caches. SQLite may retain its allocated pages for reuse; no automatic VACUUM or file deletion while playback is active. Use the mobile encrypted backup workflow for configuration export/import.

## Low-risk performance and security

EPG parser skips timestamp conversion for irrelevant channels and checks cancellation periodically. Bounds the decompressed XML input to 96 MiB, retains V6 row/window limits, truncates text fields and disables XML document-declaration processing. Oversized/malformed guides are handled as failed refreshes rather than unhandled parser errors; if failure occurs after insertion begins, the cached guide can be partial until a subsequent refresh. Provider fallback remains available. Existing refresh lock and cache invalidation prevent old in-flight lookups from repopulating the cleared cache. No changes to ExoPlayer configuration or startup flow, no permanent services or cache scans during boot.

Legacy browser onboarding rejects excessively large form posts, validates HTTP(S) URLs, avoids returning exception details to browsers and adds no-store/no-referrer/nosniff/frame-denial headers. Existing encrypted mobile-TV sync remains the recommended setup method. HTTP IPTV sources and legacy HTTP setup remain supported for compatibility; use trusted LAN and HTTPS provider endpoints where available. No claim that every local database field is encrypted or that storage/RAM is globally capped. No security audit has been performed.

## Verification

Patch application/reverse checks and a standalone JVM byte-limit test are included. The workflow runs existing sync, backup, numbers, group and source tests plus GuideByteLimitTest and builds both APKs. Android build/device tests remain required. Verify cache clear, restart, guide refresh, remote number/long OK, normal playback and backup/restore. Compare TV storage and performance before/after. No change to iptv-personal numbering generator until V6/V7 numbering migration is verified.

## Compilation optimization (V7 profile preview)
Both release apps retain R8 minification/resource shrinking and include ProfileInstaller 1.4.1 plus a small manually authored baseline profile. Rules target app startup and selected TV channel navigation paths, not the entire codebase. These are conservative seed rules, not macrobenchmark-generated profiles. Library profiles are merged by AGP. For ordinary sideloads Android schedules compilation through its own maintenance; an immediately faster first launch is not guaranteed. No ADB service, privileged permission, or forced startup compilation. The upgrade workflow checks the APK contains assets/dexopt/baseline.prof. If ADB is available, optional `adb shell pm compile -m speed -f dev.strix` requests full AOT on the device; can consume extra storage and is not required. Measure cold startup and navigation before claiming improvements. Android compilation and on-device verification are pending.
