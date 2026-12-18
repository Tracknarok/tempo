# Tempo DLNA V2 — alpha

This experimental build is for the Tempo flavor and the existing Jelly Star setup.
The receiver is on the same private IPv4 host as Navidrome, using AirReceiver's
description port (3500 by default). No multicast discovery or permanent credentials
are added; Subsonic token authentication is still required. Use only a trusted LAN
and preferably a restricted/music-only account; tokens are reusable over HTTP.

## Architecture

- MediaService switches its existing AndroidX MediaLibrarySession from its local
  ExoPlayer to a DLNA SimpleBasePlayer, rather than faking local playback.
- Main thread owns queue and player state; one dedicated worker serializes all
  SOAP network calls. Remote transport state and time are polled independently
  of the visible player. Generation numbers prevent stale replies mutating state.
- Standard Media3 play/pause, next/previous, seek and queue changes are routed
  through the DLNA player. Repeat is implemented; shuffle mode is intentionally
  not advertised in this alpha. Radios, podcasts and downloaded-only tracks
  are not supported over DLNA.
- End detection requires a recent PLAYING position near a known track duration;
  a stop mid-track, unknown duration or network failure should not silently
  advance. Short tracks, seeking and end-of-stream timing depend on the receiver.
- Device volume is exposed when the receiver reports it, and can be changed
  with the DLNA menu. Native notification / volume routing depends on Android.
- The switch-style icon selects the output menu; purple means DLNA mode selected,
  not proof that audio is playing. Port and MP3 preference are remembered.
- Switching back to local playback requests remote Stop first and transfers the
  queue, current index, position and play/pause intent. If Stop is not confirmed,
  the app stays in remote mode. Cast activation during DLNA is ignored.
- No audio is decoded or retransmitted by this remote player. The Jelly Star
  fetches its own Navidrome stream over the local server.
- V2 has a separate package (com.cappielloantonio.tempo.dlna.v2) to preserve V1
  even if GitHub's debug signing keys differ. Do not uninstall the existing app.

## Device test checklist

1. Configure Navidrome (same private IP, Legacy off), open a music album.
2. Start a track, tap DLNA, optionally select MP3, activate. Verify sound stops
   on Xiaomi and starts on Jelly Star. Close the setup dialog.
3. Native play/pause, next/previous, mini-player, title, art, progress, seek.
4. Let a short two-track album finish naturally with the screen locked; confirm
   automatic advance and correct metadata. Pause right before the end: don't advance.
5. Native notification controls, volume menu, and Android hardware keys if supported.
6. Queue edit, repeat-one and repeat-all; then disable DLNA and verify local playback.
7. Test a network interruption, then reconnect or explicitly stop. Verify no
   automatic repeated loads or playback on both phones.
8. Test original FLAC, MP3 and WMA with the MP3 option if needed.

## Verification scope

The pure-Java SOAP mock server and position/end detection tests run in GitHub
Actions before the Android build. Android SDK is not available in the authoring
workspace: compilation of the full app, AirReceiver seek/volume behavior,
notification controls, sleep/Doze behavior and end detection remain device tests.
No gapless playback, external-player state ownership, background reconnect,
shuffle-mode support or remote history/scrobble integration promised yet.

## V2.1: recovery after an unreachable receiver

If remote Stop cannot be confirmed, the setup dialog now offers **Forcer le retour
local** after the failed request. The user must confirm that a still-running
receiver might continue playing. The MediaSession returns to ExoPlayer with the
current queue and last known position, but stays paused. No further remote Stop is
queued after abandonment. Normal confirmed Stop keeps the original playback
handoff. A new native transport command invalidates the previous recovery option.
This test build has its own V2.1 app ID to keep the tested V2 installed.

## V2.2: local escape hatch independent of receiver status

A fixed **Retour local forcé** action appears in the audio-output dialog footer
whenever the DLNA mode is selected, including while ordinary Stop is pending.
It does not depend on receiving or even attempting Stop first. After explicit
consent, the app invalidates pending callbacks, stops status polling, cancels
queued operations, requests interruption of the network worker, and restores the
local queue and last known position paused. The network client rejects subsequent
requests from an abandoned session. A command that has already gone out on the
network may still execute remotely. Normal return still attempts confirmed Stop
and preserves autoplay. Test build package: com.cappielloantonio.tempo.dlna.v22.

## V2.3: local server without Internet

Subsonic requests no longer rely on Android's Internet validation. Normal HTTP
requests are attempted first, using the existing cache rules. If a connection
fails, get/search requests may use stale cached responses; writes and ping
never use the stale-cache fallback. A cache miss preserves the original
connection error instead of returning a synthetic HTTP 504. This does not
change DLNA state, queues or playback control.

Test build package: com.cappielloantonio.tempo.dlna.v23. In addition to the
existing DLNA tests, CI checks a loopback HTTP server, cached and uncached reads,
and that failed writes do not report stale success.
The active DLNA output dialog and playback status messages now use English.

### V2.3.1 (based on V2.3 stable)

- Send DIDL-Lite metadata to the renderer with the existing stream URI: title, artist, album, cover, track number, duration and audio MIME type. Access to the cover uses the same local Navidrome account token as the stream. No new external service or network permission.
- Lyrics use the in-process remote playback clock (updated by the existing DLNA transport sample), with a lifecycle-safe display ticker. No additional polling of the Jelly Star.
- A separate package and artifact `Tempo-DLNA-v2.3.1` preserve the installed V2.3. Changes in V2.4 are not included.
- Artwork and metadata display depend on the receiver implementation; synchronized lyrics require timed lyrics available from the server. Hardware testing is required.

## V2.5 — candidate for consolidation

Base: V2.3.1. Includes V2.4 source-availability protection and retains DIDL-Lite metadata.
New independent test package: `com.cappielloantonio.tempo.dlna.v25`.

### Settings and features

- Lyrics are requested by the current MediaItem ID rather than by a delayed song-info
  repository. Try getLyricsBySongId first, then legacy getLyrics. Parse LRC timestamps
  (multiple timestamps per line and offsets), honor structured timestamps, and update
  the line using the current local/remote playback clock even when the fragment lifecycle
  is STARTED. Scroll after layout. Long press the lyric sync button to show the number
  of timestamped lines; no true synchronization is possible if the server provides
  only plain text. No guessed timestamps are manufactured.
- Native shuffle materializes a random order of the *upcoming* queue, preserving the
  current and already-played tracks. Disabling restores the original order unless the
  user edited the queue in shuffle mode, in which case the edited order is kept.
- "Detect receiver" uses a bounded SSDP query and verifies the root descriptor only
  on the configured private IPv4 Navidrome host. Manual port remains available.
  Other hosts and arbitrary advertised descriptor paths are intentionally excluded.
- Optional listening history: counts sampled time (not time skipped by seeks), submits
  once after half of a >=30 s track or four minutes, and updates Tempo chronology.
  Enable Tempo's existing Scrobbling preference too. Off by default to avoid duplicate
  server-side history. No automatic retry of a write with unknown outcome.
- Experimental optional Next URI prequeue reduces inter-track gaps when the renderer
  supports SetNextAVTransportURI and echoes the exact TrackURI. Never enabled by default.
  This is not guaranteed sample-accurate gapless playback. If a queued transition becomes
  uncertain, pause/stop rather than blindly send repeated commands.
- Check authenticated ping before issuing new playback/seek requests, retaining the
  emergency local return. Remove raw HTTP bodies and authenticated stream/artwork URL
  debug logging; private same-host binding and no credential-bearing redirect remain.
  Subsonic tokens still reusable over HTTP: use a trusted network and music-only account.
- Permanent APK signing prepared. With no secrets, build a standard debug APK. When ready,
  create and back up a dedicated keystore privately. Set repository Actions secrets
  TEMPO_KEYSTORE_B64 (base64 keystore bytes), TEMPO_STORE_PASSWORD, TEMPO_KEY_ALIAS and
  TEMPO_KEY_PASSWORD. Do not commit the keystore or reveal passwords. Increment versionCode
  in future builds and keep the same application ID/signing key. Switching from an
  ephemeral debug signing key to a permanent key may require one uninstall/reinstall.

### Optional server-side lyrics enrichment

Tempo still reads local Navidrome; it does not transmit music-library searches to a third
party on its own. For automatic lyrics downloads and persistent LRC sidecars, configure
the Navidrome plugin https://github.com/J0R6IT0/navidrome-lyrics-plugin (Navidrome >=0.63).
Enable its plugin entry and add its ID (nd-lyrics) to LyricsPriority *after* existing
local sources; enable only desired providers and optional sidecar writing in the plugin
configuration. Verify the Jelly Star service can write the music directory before enabling
sidecar writing. This is separate server administration; no plugin was installed or
server configuration changed by this patch. Disable online providers on an untrusted
network or when not wanted. The plugin may not show results in Navidrome's web UI.
All-system Android audio capture/relay is a separate application as requested, not part
of Tempo V2.5.

### Device validation

1. Keep V2.3/V2.3.1 installed. Check local and DLNA playback with timed lyrics on the
   same track. Long press the lyrics button; a value of zero means the server supplied
   no usable times (try a test LRC sidecar containing synthetic timed lines).
2. Test local and remote playback, pause/resume, previous/next, shuffle, queue edits,
   repeat and emergency return with AirReceiver killed. Test Navidrome stopped separately.
3. Detect AirReceiver on the configured host; test manual port fallback.
4. Only then enable history and confirm one submission per listen. Test prequeue
   separately: it is experimental and may not be supported by this receiver.

JVM tests exercise the SOAP envelope (including DIDL, authenticated ping, Next URI),
network endpoint validation, playback completion, recovery, timestamp parse/selection,
listening time and SSDP response parsing. Full APK compilation and hardware tests are
still required.
