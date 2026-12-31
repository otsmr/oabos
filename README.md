# OAbos

YouTube subscriptions as a plain feed, with a self-hosted web server and an Android app. No Google account, ads, or recommendations.

## Features

- A subscription feed and media library with channel groups, favorites, autoplay, and public subscriptions to explore.
- Video and audio downloads over Wi-Fi, with batch downloads, adjustable parallel downloads, progress tracking, and restart controls.
- Offline playback with cached thumbnails, descriptions, and view counts.
- Fullscreen playback, Picture-in-Picture, lock-screen controls, and SponsorBlock support.
- Playback progress saved locally and synchronized with your server when connected.
- An Android TV app with remote controls, easy pairing, and a TV watch list managed from your phone or the website.
- Built-in app updates from GitHub Releases on both phone and TV.

## Explore

**Explore** (**Entdecken** on the website) opens a newest-first feed of unwatched videos from other people’s public subscriptions. Channels you already follow are excluded. Choose **Profiles** (**Profile**) at the top to browse public subscriptions and groups by person.

## CCC

**CCC** on phone, TV and website lists every Chaos Communication Congress on [media.ccc.de](https://media.ccc.de); **All events** (**Alle Veranstaltungen**) adds the other conferences published there. Talks show their speakers, views, length and tags, and play in the original language with the description in the player. On TV, open the description from the playback controls.

On the phone, downloaded talks appear under **Downloads** with the YouTube videos. Talks can be favorites like any video. Autoplay and the TV watch list only take YouTube videos, and the position in a talk stays on the device.

## Web playback

Use the eye icon on a thumbnail or in the player to mark a video as watched. It leaves the feed and Explore, while favorites and autoplay entries stay in their lists. Watched status syncs with Android.

SponsorBlock skips sponsor segments by default. Change it in **Einstellungen → SponsorBlock** for the current browser. It requires HTTPS or localhost and sends the first four characters of the video's SHA-256 hash to SponsorBlock.

## Installation

The apps connect to an existing OAbos server over HTTPS.

### Android phone

1. Open the [latest GitHub Release](https://github.com/otsmr/oabos/releases/latest).
2. Under **Assets**, download `oabos-arm64-v8a-release.apk` for an ARM64 Android phone.
3. Open the APK and allow installation from your browser or file manager if Android prompts you, then confirm installation.
4. Open OAbos, enter your server's HTTPS address, and sign in.

### Android TV

1. Download `oabos-tv-release.apk` from the [latest GitHub Release](https://github.com/otsmr/oabos/releases/latest).
2. Transfer the APK to your TV and open it with a file manager. Allow installation from that app if prompted, then confirm installation.
3. Open OAbos and enter your server's HTTPS address.
4. Approve the displayed pairing code in the phone app under **Settings → Connect a TV**, or scan the QR code and confirm on the website.

Use **Watch on TV** in the phone app or the **TV** button on a website video to add it to your TV watch list.

On TV, move between videos with the D-pad and press **OK** to play full screen. During playback, **OK** pauses or resumes, **Left/Right** seeks ten seconds, and **Up/Down** opens the playback controls. **Next** follows the list you opened. Press **Back** to hide the controls, then again to return to the selected video. Quick repeated presses add up on the timeline and the player jumps once you stop pressing. Manage favorites and video downloads on your phone.

### Updates

Updates come from the private Forgejo repository. Enter an access token once under **Settings → App updates** (see [App updates](android/docs/IMPLEMENTATION.md#app-updates)). Phone and TV then check for updates automatically on startup and daily in the background. To install an update, open **Settings → App updates → Update now** and confirm in Android's installer. Allow OAbos to install apps if prompted.
