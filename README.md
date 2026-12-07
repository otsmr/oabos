# OAbos

YouTube subscriptions as a plain feed, with a self-hosted web server and an Android app. No Google account, ads, or recommendations.

## Server setup

From the repository root:

```sh
cd server
docker compose up
```

The website runs at `http://localhost:8080`. Registration needs the invite token from `server/app/data/config.json`. For access from the Android app, expose the server over HTTPS.

## Android app

The app connects to an existing OAbos installation and supports:

- A feed and media library with channel groups, favorites, autoplay, and public subscriptions under Explore. Refreshing shows progress per channel and marks new videos.
- A subscription overview with channel artwork and controls to add or remove channels.
- Wi-Fi downloads for video or audio directly from YouTube. Paste YouTube links into the app, select multiple videos, choose the number of parallel downloads, and follow download progress. Downloads can restart automatically or manually.
- Offline access to downloaded videos and audio, cached thumbnails, descriptions, and view counts.
- Fullscreen playback, automatic Picture-in-Picture, and lock-screen playback controls for downloaded videos and audio.
- Playback progress saved locally and synchronized with the server when connected.