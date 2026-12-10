# Changelog

## Unreleased

### Added

- Arabic translations for share and save dialogs.

### Fixed

- Keep simultaneous text shares independent, including when Android recreates the share screen.
- Close streams on failure, count a copy only after the destination closes, and clean up incomplete outputs when the provider allows it.
- Keep the share screen responsive while loading file details, and report a save interrupted by process death.
- Validate shared file URIs before opening the picker and preserve the exact text of a share.
