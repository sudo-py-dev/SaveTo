# Changelog

## Unreleased

### Changed

- Require Android 7.0 (API 24) or later, matching AndroidX Core 1.20.0.

## 1.3.0 - 2026-12-10

### Added

- Arabic translations for share and save dialogs.

### Changed

- Target Android 17 (API 37).
- App data is excluded from Android backups (SaveTo stores nothing worth backing up).
- GitHub releases run the full checks first and include a SHA-256 checksum for the APK.

### Fixed

- Keep simultaneous text shares independent, including when Android recreates the share screen.
- Close streams on failure, count a copy only after the destination closes, and clean up incomplete outputs when the provider allows it.
- Keep the share screen responsive while loading file details, and report a save interrupted by process death.
- Validate shared file URIs before opening the picker and preserve the exact text of a share.
