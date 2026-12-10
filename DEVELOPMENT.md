# Developing SaveTo

## Requirements

- JDK 17
- Android SDK 37 (compile and target SDK). The app supports Android 6.0 (API 23) and later.

## Check before you push

```sh
./check.sh
```

This runs exactly what CI runs: a leftover guard (em dashes, unfinished-work markers, personal paths, private keys), then `./gradlew test lintFossDebug assembleFossDebug`.

## Common tasks

```sh
./gradlew test                    # Unit and Robolectric tests for both flavors
./gradlew assembleFossDebug       # Installable debug APK
```

The tests cover activity recreation, a slow share provider, competing text shares, malformed URIs, cancellation, a 250-entry batch, and a 128 MiB streamed copy. Low storage and provider close failures are simulated. `StringCatalogTest` checks that every translation has the English keys and placeholders and no hidden bidi control characters. A real-device test is still useful for third-party pickers and providers.

## Code map

| File | What it does |
|---|---|
| [ShareActivity](app/src/main/kotlin/com/save/to/ShareActivity.kt) | Reads the share intent, validates the URIs, opens the system picker, shows progress and errors. |
| [SaveViewModel](app/src/main/kotlin/com/save/to/SaveViewModel.kt) | Streams the copy off the main thread, closes both streams on failure, and attempts to delete incomplete files without discarding successful copies. |
| `app/src/main/res/values*/strings.xml` | User-facing text: English, Arabic, French, Hebrew, Russian. Add every new string to all of them. |

## Flavors

`foss` and `googlePlay` share the same code. CI and GitHub releases build `foss`.

## Signed release builds

For a local signed build, place the JKS in `app/` and create `keystore.properties` in the repo root (it is git-ignored). Set `storeFile` to a path relative to the `app` module, for example:

```properties
storeFile=release-key.jks
storePassword=replace-with-store-password
keyAlias=replace-with-key-alias
keyPassword=replace-with-key-password
```

Then run:

```sh
./gradlew assembleFossRelease
```

Pushing a `v*` tag runs the [release workflow](.github/workflows/release.yml). It runs `./check.sh`, builds and signs the FOSS APK from repository secrets, deletes the signing files, and publishes the APK with a SHA-256 checksum.

## Changes

Work on a branch and open a pull request against `main`; CI must pass. Add user-visible changes to [CHANGELOG.md](CHANGELOG.md) under `Unreleased`.
