<p align="center">
  <img src="graphics/brand/app-icon.svg" width="112" height="112" alt="SaveTo app icon" />
</p>

<h1 align="center">SaveTo</h1>

<p align="center">
  Save shared files and text directly from the Android share menu.
</p>

<p align="center">
  <a href="https://github.com/sudo-py-dev/SaveTo/actions/workflows/ci.yml"><img src="https://github.com/sudo-py-dev/SaveTo/actions/workflows/ci.yml/badge.svg" alt="Android CI" /></a>
  <a href="https://github.com/sudo-py-dev/SaveTo/releases/latest"><img src="https://img.shields.io/github/v/release/sudo-py-dev/SaveTo?logo=github" alt="Latest GitHub release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-orange.svg" alt="Apache 2.0 license" /></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B-brightgreen.svg?logo=android" alt="Android 6.0 or newer" />
</p>

## Install

- [Download the latest FOSS APK](https://github.com/sudo-py-dev/SaveTo/releases/latest/download/app-foss-release.apk)
- [View release notes](https://github.com/sudo-py-dev/SaveTo/releases/latest)

SaveTo appears in the system share menu, not the launcher. The guide below describes the current source code; a released APK can lag behind it.

## Save something

1. Open a file in another app and tap **Share**.
2. Pick **SaveTo** in the Android share menu.
3. Choose where to save it and confirm. For one file you can edit the suggested name. For multiple files, choose a destination folder.

<p align="center">
  <img src="graphics/examples/share-to-save.png" width="900" alt="Illustrated workflow: Share a file, choose SaveTo, then pick a destination" />
</p>

The illustration shows the steps, not a device screenshot. The share menu and file picker can look different depending on your Android version and the app you share from.

You can also share text, including a link sent as text, to save it as a UTF-8 `.txt` file. SaveTo uses Android's system file picker (Storage Access Framework) and does not request broad storage access. See the [privacy policy](PRIVACY_POLICY.md).

## Build and test

Use JDK 17 and Android SDK 36. SaveTo supports Android 6.0 (API 23) and later and targets Android 16 (API 36).

```sh
./gradlew test                    # Unit and Robolectric tests for both flavors
./gradlew assembleFossDebug       # Installable debug APK
```

The tests cover activity recreation, a slow share provider, competing text shares, malformed URIs, cancellation, a 250-entry batch, and a 128 MiB streamed copy. Low storage and provider close failures are simulated. A real-device test is still useful for third-party pickers and providers.

[ShareActivity](app/src/main/kotlin/com/save/to/ShareActivity.kt) handles the share request and system picker. [SaveViewModel](app/src/main/kotlin/com/save/to/SaveViewModel.kt) streams the copy off the main thread, closes both streams on failure, and attempts to delete incomplete files without discarding successful copies.

For a signed FOSS build, configure `keystore.properties` locally and run `./gradlew assembleFossRelease`. See the [release workflow](.github/workflows/release.yml) for the required signing properties.

## Artwork

- [App icon](graphics/brand/app-icon.svg)
- Store artwork: [Play Store icon](graphics/store/play-store-icon.png), [English feature graphic](graphics/store/feature-graphic-en.png), [Hebrew feature graphic](graphics/store/feature-graphic-he.png)
