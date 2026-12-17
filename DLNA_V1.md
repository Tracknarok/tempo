# Tempo DLNA v1 — essai local (fork Tracknarok)

This experimental change adds a separate remote-control panel to the existing Tempo player.
The original Wi-Fi-without-Internet correction stays in place. The normal player and Cast code
are not replaced.

## Test on the Jelly Star

1. Start Navidrome and AirReceiver (DLNA / Media Renderer) on the Jelly Star.
2. Connect the Xiaomi to the same trusted private network.
3. Build the `dlna-v1` branch using **Build Tempo DLNA**.
4. Install the debug APK as **Tempo DLNA** (separate application ID, no uninstall needed).
5. In Tempo DLNA, configure the Jelly Star's current private IPv4 Navidrome address.
   Use token authentication, not legacy password authentication.
6. Start a song, open the expanded player and press **DLNA**.
7. Port 3500 is the AirReceiver HTTP device-description port verified on this device.
   Press **État / position**, then **Envoyer / lire la piste**. Playback is transferred;
   Tempo pauses its local player after AirReceiver accepts Play.
8. Try Pause/Reprendre, volume, and manual previous/next through the snapshot of the queue.
   Close the panel only if you want to leave the last track playing remotely.

The application sends an HTTP SOAP SetAVTransportURI and Play request to the renderer
described by the XML on the same host as the configured Navidrome server.
The audio is fetched directly by the renderer. The original format is requested by
default; the panel can request MP3 transcoding as an optional compatibility test.

## Scope and trust

- The private IPv4 address comes from the configured server. No IP, device UUID or
  personal credential is hard-coded. The receiver is intentionally on that same host.
- The renderer receives a reusable Subsonic token and salt in the stream URL.
  Do not cast on untrusted networks or use a renderer you do not trust. HTTP exposes
  this token to the local network. Legacy passwords are rejected by the new panel.
  Prefer a dedicated non-admin Navidrome account.
- The remote panel commands are separate from Tempo's regular controls.
  Its queue is a snapshot; it supports manual previous/next only. No automatic track
  advance, notification controls, persistent remote session, or SSDP discovery in v1.
- The JVM tests exercise SOAP and descriptor parsing against a mock receiver; Android
  compilation and actual authenticated streaming remain to be tested.
- Debug APKs produced by different GitHub-hosted runners may have different signing
  keys; updating this experimental app may require uninstalling **Tempo DLNA** only.
