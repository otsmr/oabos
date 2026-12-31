# OABOS Android

The Android phone and TV apps connect to an existing HTTPS OABOS installation using the dedicated version 1 JSON API at `api/app.php`. The apps use the existing session cookie, stored encrypted on-device. Feeds, subscriptions, favorites, channel groups, progress and watch lists come from JSON; the apps do not parse the website's HTML. Deploy the updated server before updating the app. Older Android clients and the website can continue using their existing endpoints.

Choose **Downloads** to play saved videos, see transfer progress, or cancel a queued item. Long-press a video in the feed to select several videos for a batch. Set the default quality and parallel download limit under **Settings → Downloads**. Downloads queue in the background, use Wi-Fi, and retry automatically with increasing delays after failures. Playback started from Downloads keeps Up Next limited to files saved on the device.

Enable **SponsorBlock** in the Playback settings to skip sponsored segments during playback. OAbos looks up segment times using a short hash prefix. It fetches and caches segment data for existing downloads in the background when connected, as well as for new downloads.

The local library includes the loaded feed, subscriptions, favorites, autoplay, Explore results already viewed, and playback history. OAbos also caches artwork it has loaded and descriptions and view counts it has received for opened or downloaded videos. Switching apps with the player open enters Picture-in-Picture on supported devices. Downloaded videos and audio use a Media3 playback service with lock-screen controls. Online playback uses YouTube's embedded player. The app saves playback locally and syncs in the background when connected. If the server position has changed since the last known version, the app keeps the server version. Local history survives when server progress expires.

Phone and TV suppress YouTube captions when the embedded player loads, changes playback state or reloads its caption module. On WebViews supporting document-start scripts, a hook restricted to YouTube embed pages also hides caption overlays and selects the audio track explicitly labeled as original, reapplying these choices if YouTube resets them. The embed uses English UI labels so the original-track marker can be recognized; this does not select English audio. Original-audio selection uses YouTube's internal player methods and is best-effort: the public IFrame API has no supported audio-track selector. When track metadata or the WebView feature is unavailable, the app cannot guarantee original audio. Subtitles burned into the video itself cannot be removed.

Use the OABOS website to sign in with or create a passkey. The app can remove existing passkeys and exposes password reset links when the server grants the account admin access. Native passkey sign-in requires the server to associate its domain with the signed Android app and accept its WebAuthn origin.

Explore requests `explore` with `feed=1` for the public profiles and the first page of videos. The server merges its channel caches, excludes the viewer’s subscriptions and watched videos, and returns a cursor for older pages. The app caches the first page per account for offline use and rechecks local subscriptions and watched status when displaying it. The Profiles button opens the original profile directory. Older clients can still request `explore` without `feed` for the directory alone.

The CCC tab talks to the public API at `api.media.ccc.de` directly, without the OAbos server. A talk is a `Video` with a `Talk`; `Video.synced` is false for it, which keeps it out of autoplay, the TV watch list and progress sync. Favorites take talks: `star` accepts the talk as JSON in `talk` plus its `thumbnail`, and `bootstrap` returns both. Conference and talk lists are cached for offline use. The recording is chosen when a talk is opened or downloaded (`pick` in `CccClient.kt`): original language, H.264, no slides-only version, up to 1080p for streaming and the download quality for downloads. Streams use the Media3 playback service, downloads the same yt-dlp worker as YouTube videos.

## Build and install

Use JDK 17, Gradle 8.9, Android SDK 35, and Build Tools 35.0.0.

```sh
gradle :app:testReleaseUnitTest :app:assembleRelease
```

GitHub Actions publishes the signed phone APK `oabos-arm64-v8a-release.apk` and the universal TV APK `oabos-tv-release.apk`. The TV APK opens the TV interface from both standard and Leanback launchers and includes 32-bit ARM and x86 libraries. The phone APK also detects TV mode and Leanback devices. Updates and media session launches use the same TV detection. Build it locally with `gradle -PtvBuild=true :app:assembleRelease`. Both APKs use the same package and signing certificate. The workflow verifies release mode, architecture, and signing certificate before uploading.

Keep the release keystore (`app/signing/oabos-release.p12`) and its password (`app/signing/oabos-release.password`) locally; Git ignores both. Android requires the same signing certificate for future upgrades, so back up both files securely. Moving from the earlier debug APK to the release APK requires a fresh install and removes data stored locally by the debug APK.

### GitHub Actions signing secrets

The workflow lives at `.github/workflows/android.yml` in the repository root and runs Gradle from `android/`. In the GitHub repository, open **Settings → Secrets and variables → Actions → New repository secret** and add:

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | The existing `app/signing/oabos-release.p12` file encoded as Base64. On macOS, run `base64 -i app/signing/oabos-release.p12 | pbcopy` from the Android directory, then paste into the secret field. |
| `ANDROID_KEYSTORE_PASSWORD` | The contents of `app/signing/oabos-release.password`. On macOS, run `pbcopy < app/signing/oabos-release.password` and paste into the secret field. |

Alternatively, after authenticating the GitHub CLI, run these commands from the Android directory to upload both values without printing them (replace `OWNER/REPOSITORY` with the Android repository):

```sh
base64 -i app/signing/oabos-release.p12 | gh secret set ANDROID_KEYSTORE_BASE64 --repo OWNER/REPOSITORY
gh secret set ANDROID_KEYSTORE_PASSWORD --repo OWNER/REPOSITORY < app/signing/oabos-release.password
```

Base64 is only an encoding; store the encoded key as a secret, never in the workflow YAML or a committed file. See [GitHub's Actions secrets documentation](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets).

The workflow restores these two files for pushes and manual runs, uses the existing key alias `oabos-release`, verifies the existing signing certificate, and deletes the restored files afterward. Pull requests build and test a debug APK without release credentials, including contributions from forks. After saving the secrets and pushing the workflow change, run **Actions → Android ARM64 release → Run workflow** on `main` to build and publish the current app version.

## Native API and TV pairing

All native API operations use form-encoded `POST` requests to `api/app.php`, with an operation in `type`. Responses are JSON with `Cache-Control: no-store`. Authenticated requests send the `odmin_token` cookie. No API keys or credentials are placed in URLs.

| Operation | Purpose |
| --- | --- |
| `authenticate` | Existing password login, registration or reset via `auth_action`; successful requests set the session cookie. |
| `bootstrap` | API version, account ID, structured videos, channels, cursor, progress, favorites, Autoplay, TV watch list, groups and account capabilities. |
| `feed_page`, `channel_feed`, `channel_videos` | Structured video objects, including timestamps, artwork, duration and views; no rendered cards. |
| `device_start` | Anonymous TV request; returns an eight-character `user_code`, private `device_code`, expiry and poll interval. |
| `device_approve` | Signed-in phone approves a `user_code` for its account. |
| `device_poll` | TV submits both codes; returns `pending` or consumes the approval and sets a new TV session cookie. |
| `tv_queue`, `tv_queue_add`, `tv_queue_remove` | Read or change the current account's TV watch list. Add/remove use `id`; additions accept the video's title, channel and metadata. |
| `logout` | Revoke the current session. |

The API also exposes the existing subscription, favorites, settings, progress, discovery and passkey-management operations. Authentication failures use HTTP 401; pairing expiry or unknown requests use 404, repeated approval uses 409, throttling uses 429, and storage failures use 503. Legacy operation validation errors also return an `error` field.

On TV, open OAbos from the TV launcher and enter the HTTPS server URL. Approve its code using **Settings → Connect a TV** in the phone app, **Settings → TV verbinden** on the website, or the TV's QR code. The QR code opens `pair.php?code=…`; it contains only the public code, never the TV's private polling secret. The web page requires sign-in and explicit confirmation, protects approval with a CSRF token, and does not approve devices on GET.

Codes expire after ten minutes and can be consumed once. The server stores hashes of both codes, limits pending requests and enforces a five-second polling interval. The TV stores its resulting session through the same encrypted session storage as the phone app. Signing out on TV revokes that session; changing the account password also revokes other sessions.

The TV watch list is stored separately in `data/user/<id>/tv_queue.json`, with locked additions/removals so other devices cannot overwrite concurrent changes. It is shared by TVs signed into the same account and refreshes every ten seconds while the TV is visible. Completed videos leave the TV watch list and playback continues with the next item in that list. On TV, the phone's Autoplay queue is used only when playing from the Autoplay section.

The TV app opens on Feed. The top row switches between Feed, TV watch list, Explore, Favorites, Autoplay and History. Back from another top-level tab returns to Feed. Every video in these sections has one remote focus target, including its thumbnail, duration, progress, title and channel. Use the D-pad to move between cards and OK to play. Returning from the player restores the selected card or the nearest remaining position if the video has left the list. Manage lists from the phone or website. Video downloads and download settings are available on the phone.

TV playback fills the screen, hides Android's system bars and keeps the display awake. Each video starts with the picture alone. The custom TV controls appear on demand over the bottom of the video, with a seekable timeline, time indicators and playback buttons. They hide automatically during playback and stay visible while paused. The title is available to screen readers. While the video has focus, press Left/Right to seek ten seconds, OK to play/pause, or Up/Down to focus the controls. Back hides the controls first, then returns to the feed. Media play/pause, seek and Next buttons also work. Open Settings in the top row to toggle SponsorBlock, check for updates or sign out. SponsorBlock is enabled by default on a new TV installation. TV uses the shared in-app player and progress synchronization. Existing local files remain playable.

Tests: `php server/tests/storage_test.php`, `php server/tests/app_api_test.php`, Android unit tests, and `TvPlaybackTest` for feed grid navigation, playback, sponsor skipping and remote controls. The server workflow additionally exercises a real disk-full temporary filesystem.

## App updates

The updater reads the latest stable, non-draft release of the private repository `otsmr/oabos` on `https://git.oproj.de` (`UPDATE_SERVER` and `UPDATE_REPOSITORY` in `UpdateRelease.kt`). It needs a Forgejo access token, entered once per device under **App updates**. Create one per device in Forgejo under **Settings → Applications**: repository access **Specific repositories** with only this repository, permission `repository: Read`. The token is stored encrypted with an Android Keystore key and is sent only to that server. Without a token the app does not check for updates. Revoke a lost device by deleting its token in Forgejo. It checks on foreground entry at most once every six hours and schedules a daily background check through WorkManager. Failed automatic checks back off for fifteen minutes. **App updates → Check for updates** always permits a manual retry. Automatic prompts wait until video playback closes; a background check does not download or install anything.

Each release must contain `oabos-update.json`, `oabos-arm64-v8a-release.apk`, and `oabos-tv-release.apk`. The JSON manifest records the APK version code/name, minimum Android version, supported ABIs, byte sizes and SHA-256 checksums. ARM64 phones use the smaller phone APK; TVs and other supported architectures use the universal APK. The manifest's version must match the release tag. Only a strictly larger Android version code is offered.

Choosing **Update now** starts a foreground WorkManager download with progress and cancellation. The APK is streamed into private app cache, checked for the exact size and checksum, and parsed to verify the package name, version and signing certificate against the installed app. Failed or incomplete downloads are discarded. The installer receives a read-only `content://` URI through a FileProvider restricted to the update cache. No account data is exposed or reset.

Android may first require enabling **Allow from this source** for OAbos. After returning from that settings screen, installation continues automatically if permission was granted. Cancelling the installer does not reopen it in a loop; use **Install update** to retry. Android performs the final installation with its normal confirmation. A differently signed debug APK cannot be updated to a release APK in place. See [Android's install-source permission documentation](https://developer.android.com/reference/android/content/pm/PackageManager#canRequestPackageInstalls()).

To bootstrap the updater, manually install a signed version containing it once. The Forgejo workflow is `.forgejo/workflows/android.yml`. Successful pushes to `main` and manual workflow runs on `main` automatically publish the app version declared in `android/app/build.gradle.kts`; a manual Git tag is not required. The workflow derives a tag such as `v0.3.1` from the verified APK manifest and creates it at the exact commit used for the build. Pushing a matching version tag also remains supported. Pull requests do not publish releases.

For each new release, increase both `versionCode` and `versionName` before pushing to `main`. If that version is already published, the workflow reports it and keeps its assets unchanged. A new version must have a larger `versionCode` than the latest release so installed apps can update.

The workflow verifies both APKs, generates `oabos-update.json`, uploads all three files to a draft release with `.forgejo/scripts/publish_release.py`, and publishes only after all uploads succeed. A draft left by a failed run is replaced on the next run. The signing secrets are the same as for ordinary APK builds; add them in Forgejo under the repository's **Settings → Actions → Secrets**.

`.github/` still builds releases on GitHub until the move to Forgejo is finished. Forgejo ignores it because `.forgejo/workflows` exists, but uses `.github/scripts/build_update_manifest.py`.

Release checks and manifest validation have unit tests; Android instrumentation tests verify actual APK certificates, rejection of wrong packages and same-version installs, and FileProvider isolation. Run `python3 .github/scripts/test_update_manifest.py` and `python3 .forgejo/scripts/test_publish_release.py` to check manifest generation and publication, including first releases, explicit tags, retries, unchanged versions, invalid artifacts and upload failures.

If the files were already tracked in another checkout, run `git rm --cached app/signing/oabos-release.p12 app/signing/oabos-release.password` there and commit the removal; this keeps the local files. Ignoring or untracking files does not remove them from previous commits. If the key and password were previously exposed to untrusted readers, consider them compromised; replacing an installed app's signing key requires planning to preserve update compatibility.
