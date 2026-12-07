# OAbos

YouTube subscriptions as a plain feed, with a self-hosted web server and an Android app. No Google account, ads, or recommendations.

## Server setup

From the repository root:

```sh
cd server
docker compose up --build
```

After updating the server, run the same command to rebuild the image with any new PHP extensions.

The website runs at `http://localhost:8080`. Registration needs the invite token from `server/app/data/config.json`. For access from the Android app, expose the server over HTTPS.

## Android app

The app connects to an existing OAbos installation and supports:

- A feed and media library with channel groups, favorites, autoplay, and public subscriptions under Explore. Refreshing shows progress per channel and marks new videos.
- A subscription overview with channel artwork and controls to add or remove channels.
- Wi-Fi downloads for video or audio directly from YouTube. Paste YouTube links into the app, select multiple videos, choose the number of parallel downloads, and follow download progress. Downloads can restart automatically or manually.
- Offline access to downloaded videos and audio, cached thumbnails, descriptions, and view counts.
- Fullscreen playback, automatic Picture-in-Picture, and lock-screen playback controls for downloaded videos and audio.
- Playback progress saved locally and synchronized with the server when connected.

## Android TV

Install `oabos-tv-release.apk` from GitHub Actions on your TV and enter your server's HTTPS address. The TV displays a pairing code and QR code. Approve it in the phone app under **Settings → Connect a TV**, on the website under **Settings → TV verbinden**, or by scanning the QR code with your phone and confirming on the website.

Use **Watch on TV** in the phone app or the **TV** button on a website video to add it to your account's separate TV watch list. The TV refreshes the list automatically. Videos play inside OAbos using the same player and SponsorBlock logic as the phone app. SponsorBlock is enabled by default on a new TV installation; the remote controls playback and seeking.

Deploy the updated server before installing the updated Android app. Both phone and TV use the JSON API at `api/app.php`; the website and older clients keep their existing endpoints. See the [API and TV guide](android/docs/IMPLEMENTATION.md#native-api-and-tv-pairing).

## App updates

Phone and TV check [GitHub Releases](https://github.com/otsmr/oabos/releases) automatically on startup and daily in the background. **Settings → App updates → Update now** downloads and verifies the correct APK, then opens Android's installer. The first update may require allowing OAbos to install apps; Android still asks you to confirm installation. Checks do not interrupt video playback. App updates also work before signing in.

Install the first version containing this updater manually. To publish version `0.3.1`, commit and push the changes, then push a matching tag:

```sh
git tag v0.3.1
git push origin v0.3.1
```

The Android workflow builds both signed APKs, creates a checksum manifest, and publishes them together as a GitHub Release. Configure the signing secrets first. For future releases, increase both `versionCode` and `versionName` in `android/app/build.gradle.kts` before pushing the matching version tag. See [update details](android/docs/IMPLEMENTATION.md#github-app-updates).
