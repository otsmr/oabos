# OABOS Android

The Android app signs in to an existing HTTPS OABOS installation. It uses the session cookie and the current PHP endpoints. Feed cards, subscriptions, favorites, channel groups, and the autoplay queue are read from the same account page the website uses.

Choose **Downloads** to play saved videos, see transfer progress, or cancel a queued item. Long-press a video in the feed to select several videos for a batch. Set the default quality and parallel download limit under **Settings → Downloads**. Downloads queue in the background, use Wi-Fi, and retry automatically with increasing delays after failures. Playback started from Downloads keeps Up Next limited to files saved on the device.

Enable **SponsorBlock** in the Playback settings to skip sponsored segments during playback. OAbos looks up segment times using a short hash prefix. It fetches and caches segment data for existing downloads in the background when connected, as well as for new downloads.

The local library includes the loaded feed, subscriptions, favorites, autoplay, Explore results already viewed, and playback history. OAbos also caches artwork it has loaded and descriptions and view counts it has received for opened or downloaded videos. Switching apps with the player open enters Picture-in-Picture on supported devices. Downloaded videos and audio use a Media3 playback service with lock-screen controls. Online playback uses YouTube's embedded player. The app saves playback locally and syncs in the background when connected. If the server position has changed since the last known version, the app keeps the server version. Local history survives when server progress expires.

Use the OABOS website to sign in with or create a passkey. The app can remove existing passkeys and exposes password reset links when the server grants the account admin access. Native passkey sign-in requires the server to associate its domain with the signed Android app and accept its WebAuthn origin.

## Build and install

Use JDK 17, Gradle 8.9, Android SDK 35, and Build Tools 35.0.0.

```sh
gradle :app:testReleaseUnitTest :app:assembleRelease
```

GitHub Actions builds one signed ARM64 release APK and publishes `oabos-arm64-v8a-release.apk` as a direct download. The workflow verifies the APK’s architecture, release mode, and signing certificate before uploading.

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

The workflow restores these two files for pushes and manual runs, uses the existing key alias `oabos-release`, verifies the existing signing certificate, and deletes the restored files afterward. Pull requests build and test a debug APK without release credentials, including contributions from forks. After saving the secrets and pushing the workflow change, run **Actions → Android ARM64 release → Run workflow** on `main` to verify signing.

If the files were already tracked in another checkout, run `git rm --cached app/signing/oabos-release.p12 app/signing/oabos-release.password` there and commit the removal; this keeps the local files. Ignoring or untracking files does not remove them from previous commits. If the key and password were previously exposed to untrusted readers, consider them compromised; replacing an installed app's signing key requires planning to preserve update compatibility.
