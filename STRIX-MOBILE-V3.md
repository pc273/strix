# Strix TV + Mobile — V3 development preview

Based on the supplied Strix source archive plus the existing V2 patch. The original `:app` TV module and `dev.strix` application ID are retained. `:app-mobile` has the independent ID `dev.strix.mobile`. This archive contains source, not APKs.

## Build

JDK 17, Android SDK 36, Gradle wrapper and access to dependency repositories are required. Run:

```sh
chmod +x gradlew
./gradlew :app:assembleRelease :app-mobile:assembleRelease --stacktrace
```

The included CI workflow assembles both and uploads each as a separate artifact. Output folders are `~/.strix-build/strix/app/outputs/apk/release/` and `~/.strix-build/strix/app-mobile/outputs/apk/release/`. Release builds use the existing debug signing convention for development only. To update an installed TV APK without uninstalling, use the same signing key as that installation and a compatible version code. Back up existing setup before installation; uninstalling deletes local settings. The old apply-upgrade workflow is removed because its patch is already integrated.

## Setup and sync

1. Install the TV and mobile builds. Keep both devices on the same private LAN.
2. TV: Menu > Pair mobile / Sync (or Pair Strix Mobile from first-run setup).
3. Phone: Sync TV > Photograph TV QR. Alternatively read a QR photograph or paste the full private URL (including its #key) copied from Lens. Camera preview resolution varies; use a saved image or paste if decoding fails. Do not share the pairing URL or photographs; delete them after use.
4. For existing TV configuration, choose Pull settings from TV first. To configure from scratch on the phone, enter the source in Settings and save, then choose Send settings to TV. Each transfer needs a new QR. Confirm the replacement prompt; destination configuration is replaced, not merged.
5. For a push, choose Apply and return on the TV to recreate the channel screen with the new preferences. The destination independently imports its playlists if needed. Refresh the EPG from Settings if necessary.

Supported sync: M3U/combined sources, Xtream credentials, live addon manifests, ordered favourites, saved addon library, EPG URL, last/startup channel, TV fullscreen/favourites/cycle/auto-stream settings. Playback tuning remains local. Existing channel identifiers determine favourite matching; changing/reordering playlist sources can change those identifiers. There is no custom channel-group editor, arbitrary number remapping, group hiding, cloud sync, automatic background sync, or movies/series catalogue in this preview. Favourite reordering is via up/down buttons, not drag-and-drop.

## Architecture and security

Only the mobile module contains the phone UI, QR-image decoding, and phone player screen. TV sync opens a local listener only in the pairing route, with an expiring single-use 256-bit QR key. AES-GCM encrypts and authenticates the payload with a random nonce and direction-specific associated data. Key is not sent in the HTTP request. A new QR is required for each pull/push. Legacy browser setup remains separate and retains its original HTTP behaviour. Use on a trusted LAN; the protocol has not undergone independent security review. Import and credential/preferences writes are not one transaction across Room and preferences. An interrupted import may need to be retried. The phone's all-channel list is not paged; TV continues using existing paging. A TV pairing session can temporarily use CPU/network to refresh sources, but is not launched at boot.

## Verification

- Original V2 patch applied cleanly to supplied source.
- Standalone Kotlin/JVM smoke test passed for encryption round trip, nonce uniqueness, direction binding, wrong key, tampering and payload bounds.
- Android compilation and hardware testing are NOT completed. Gradle distribution download failed with UnknownHostException and no Android SDK was available here. CI contains the commands needed to build and run the encryption unit test.
- Test on both devices: first run, push/pull, bad/expired QR, cancelled sync, source failures, favourites/order, remote number switching, fullscreen boot, addon search, stream playback, back navigation, landscape/portrait, RAM and startup timing. Verify before replacing your daily-use TV build.
