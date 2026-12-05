# Strix changelog

## Unreleased

## 0.9.1 — Source switching, frozen-picture recovery and clearer guide text

### Playback and remote controls

- If a channel’s picture freezes while the stream keeps running, Strix treats it as a failed stream after about 8 seconds: it moves to the next source, or reconnects a channel that has only one. A provider that keeps sending the same still image cannot be detected this way.
- In fullscreen on TV, Right plays the channel’s next source and Left the previous one. On a channel with a single source, either key reconnects it. Up, Down, CH+ and CH− still change channel.
- The fullscreen banner shows which source is playing, for example “Source 2 of 3 · IPTV · example.com”, and the Sources page marks it “▶ Playing”. The phone player shows the same in its status line.

### Channel browsing and programme guide

- The preview beside the channel list spends its space on the guide: the programme’s time, its title on up to two lines, as much of the synopsis as fits, and what is next. Long text ends with “…” instead of being cut off, and the synopsis no longer scrolls by itself. The channel name still appears there when there is no guide data.
- In the TV guide, titles that do not fit a short programme end with “…” instead of breaking in the middle of a word.

### Playback lab (TV, Settings → Experimental)

- Type how many seconds of settled fullscreen playback Strix waits before preparing the channel list (0–60, default 15).

## 0.9.0 — Playback recovery, quicker remote and a clearer TV look

### Playback and remote controls

- Play IPTV channels that need the player headers named in the playlist (`#EXTVLCOPT`, `http-user-agent`/`http-referrer` attributes, `#EXTHTTP` and `url|User-Agent=…`). Strix sends only User-Agent, Referer and Origin from a playlist, on every request of that stream. Refresh the playlist once after updating to pick them up.
- A stream that recovered and then played for 30 seconds gets the full retry budget again, so a later blip is handled like the first one. A single IPTV source that loses its connection or returns a server error retries after 1, 2 and 4 seconds instead of once. After standby, Strix waits up to 10 seconds for Wi-Fi to reconnect before retrying.
- A short rebuffer or reconnect keeps the last picture on screen with a small “Buffering…” label instead of going black, and Now/Next stays put. A new channel still shows no picture until its own first frame.
- On TV, an unavailable channel now retries on its own after 5, 15, 30 and 60 seconds, then every 2 minutes for up to 10 minutes, and right away when the network comes back. The screen shows “Retrying in 15 s · Press OK to retry now”. Addon channels resolve fresh stream links on each attempt, so an addon that was slow or offline at startup recovers without pressing OK. Retries stop when you change channel, pause or leave Strix.
- While Strix switches to a channel’s backup source, the spinner says “Trying backup 2 of 3”.
- Live channels show “Channel unavailable” after 30 seconds if the initial tune or recovery still hasn’t found a working stream, even when several backups are slow. Automatic retries can still bring the channel back.
- On TV, a quick run of CH+ or CH− presses shows each channel as you pass it and tunes only the one you stop on, so a burst no longer starts and drops several streams. A single press still tunes immediately.
- On TV, holding OK in fullscreen opens Sources after half a second, while you are still holding it. Releasing OK no longer activates the first item in Sources.
- In the TV menu, opening a page puts focus on its first option instead of Back, and Back returns you to the option you came from, including deep in Settings.
- Remove the TV setting “Auto-play first working addon stream”. Play on TV always starts the first working stream; choose a specific one in Sources. The phone app keeps the setting, and backups still carry it.

### Channel browsing and programme guide

- Adding or removing a favourite no longer reloads All Channels or a category, so the list keeps its position and focus. Favourites and custom groups still update straight away.
- Switching between the channel list, the TV guide, setup and sync is instant instead of fading over the video.
- The TV guide opens on the channel you are watching instead of the first channel.
- The programme guide refreshes itself when it is more than 12 hours old or runs out within 6 hours. The download waits until playback has settled and runs at low priority.
- Playlists refresh themselves after 12 hours, only while a channel is playing fullscreen. When the provider reports the playlist is unchanged, Strix keeps the current list without rewriting it.

### Look and feel (TV)

- Larger, easier-to-read text across the TV app: channel names at 20 sp, nothing smaller than 16 sp, and page titles at 32 sp.
- Channel rows are 64 dp with right-aligned numbers, a logo plate, the programme on now and a thin progress bar. A focused row lifts slightly with a blue frame, the same style used for buttons, menu rows and the guide.
- The fullscreen banner shows the channel number badge, logo, name, the current programme with its times and progress, what is next, and the time.
- The TV guide opens with logos, highlights what is on now and shows the time. Times in the guide and on the banner follow the TV’s 12- or 24-hour setting.
- Loading shows a spinner, empty lists explain themselves, a failed refresh offers Retry, and an unavailable channel shows its message on a panel.
- Header controls and buttons use solid surfaces. The sync screen focuses its button straight away and shows a larger QR code.
- Visual effects behind video are cheaper: no shadow under the channel-number badge, and the zoom into fullscreen, the black backdrop and the banner fade no longer redraw the screen layout on every frame.

### Playback lab (TV, Settings → Experimental)

- A playback stats overlay shows the decoder, picture size and frame rate, dropped frames, rebuffers, buffered seconds, playback speed, display refresh rate, screen density and Android version, updated once a second. It is off by default and does nothing while off.
- Try fullscreen on SurfaceView, which switches instantly instead of zooming, and a gentler 0.98× buffer build-up. Both are off by default; compare them with the overlay on your TV.

### Performance

- The TV app download is about 1 MB smaller (3.6 MB instead of 4.6 MB), and there is a third less code to load at startup.

## 0.8.0 — TV playback, channel navigation and guide

### Playback and remote controls

- On TV, check the saved provider while the opening screen is being drawn so playback can start preparing earlier.
- Start fullscreen playback from the last watched or first available member of a saved group before loading its channel list.
- On TV, quick CH+ and CH− presses now advance in the order you press them. Returning to the list or entering a channel number clears pending steps.
- On TV, press Back to erase the last digit of a channel number. Erasing the final digit cancels the tune and keeps you on the current screen.
- Reduce lookup time for CH+, CH−, and keypad tuning in All Channels. Tuning a saved library channel by its assigned number can start before its list position is known.
- On TV, channel keys reuse recent favourite positions. After playback settles, the list prepares one page around the current channel and loads more rows as you browse.
- Number IPTV and addon channels from 1 in Favourites and custom groups. Use the remote keypad to tune by position in the active group.
- Tune a saved-group number without loading every channel row.
- After at least 20 seconds in standby or away from Strix, a playing, seekable live channel catches up while leaving room for your adaptive buffer. Paused programmes stay paused, and on-demand videos resume where you left them.
- Reuse the saved provider settings on channel changes, including immediately after setup or sync.
- On TV, play a source, reorder backups, or add an IPTV or addon backup from one Sources screen. Hold OK in fullscreen to open it.
- Start a healthy grouped IPTV channel before looking up its other sources. A remembered working source keeps its priority, and an intentionally paused stream waits for resume before retrying.
- Choosing Auto-play in Sources now reapplies the current source order and last-working preference, including on the channel already playing.
- Keep addon playback headers on the selected stream’s origin, including when media resources or redirects use another host.

### Channel browsing and programme guide

- Reuse channel names when refining a TV search in Favourites or a custom group. Results keep their original group numbers and load as you browse.
- Reduce the database work needed to browse large playlists in All Channels and the TV guide.
- When a playlist repeats a channel, search shows it once using its latest name and provider group. Existing catalogues get the same correction on upgrade. TV search now tells you when there are no matches.
- Press OK on a TV guide row to watch that channel. Strix can open the guide from the remote’s Guide key on devices that deliver it to the app.
- After tuning from the TV guide, channel keys and Back follow the selected channel. A guide selection within the active saved group keeps its group order.
- Highlight the focused TV guide row with a blue outline. The current-time marker updates every minute and the schedule advances at each half-hour.
- Match XMLTV programmes by channel ID or an unambiguous channel name when IPTV and guide providers use different IDs.
- Turn off programme guide downloads and lookups while keeping the guide URL saved.
- Download the first guide automatically after setup and settled playback. A failed refresh keeps the previous guide available, and TV guide settings now report invalid URLs and refresh results.
- Let fullscreen playback start before loading Now/Next. After a channel refresh, wait for the TV to settle before downloading the guide in the background.

### Setup and imports

- Use browser setup for public links on your home network. Enter private playlists and Xtream logins directly on TV or transfer them using encrypted phone sync.
- Keep the selected provider and its channel list together when Android stops Strix during setup or sync.
- Keep the previous catalogue if a configured playlist has no playable channels or new source settings fail to save. Recover the catalogue when upgrading an early installation.
- Keep private playlist URLs out of saved channel IDs and unnamed channel labels. Existing favourites, groups, numbers and backup source order carry over when upgrading or restoring a backup.
- Keep commas in channel names when importing M3U playlists.
- Import channel categories offline and browse large phone catalogues in pages. Bulk selection works across pages.
- Keep focus on the selected source when reordering. TV menus and status messages are available in French, toggles expose their state to accessibility services, and phone sync reports when the TV has already applied settings.

## 0.7.9 — TV playback and remote controls

- Buffer a little more video on the first automatic fullscreen tune to reduce early stalls on TV.
- Retry the last channel automatically on wake if it failed. Press OK on an unavailable channel to retry it directly.
- Use the remote’s dedicated CH+ and CH− buttons to switch channels in fullscreen.
- Record why live playback recovery starts in the Android log without including stream URLs.

## 0.7.8 — TV startup and setup

- Tune the startup channel immediately in fullscreen. The channel list warms up after 15 seconds of continuous playback or loads as soon as you open it. Channel stepping and number entry work while the list is loading.
- Press Left from the TV channel list for Search and Right for Menu. Open app-wide settings from Menu. TV text fields open the keyboard when you press OK.
- Press OK in fullscreen to see the channel name and Now/Next programme info when available. Hold OK for playback sources. Open the full schedule from Menu → TV guide.
- Enter IPTV playlist or live addon links directly on TV, sync from the mobile app, or choose phone browser setup when needed.
- Show or hide All channels and Favourites from Home lists on TV or mobile. Sync and encrypted backups include these choices.
- Improve stream fallback timing, keep a single-source retry for IPTV, and fix accidental pauses when confirming channel numbers.
- Reduce addon-only import work by bounding catalogue requests and filtering for live TV. Keep the existing channel list if an M3U or Xtream refresh fails.
- Refresh the TV and mobile interfaces and give each app its own launcher name and icon. On mobile, choose the backup file first, then enter the password with autofill and a visibility toggle.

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
