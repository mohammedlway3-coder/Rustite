# GeckoView browser-shell migration status

**Status: implemented as the regular browser engine.** This document replaces the original migration checklist, which described an earlier WebView-based browser architecture and is no longer an active implementation plan.

## Current engine split

- Regular browser tabs are hosted by the native Rustite browser shell and rendered with Mozilla GeckoView.
- Void website cards use Android System WebView.
- The launcher aliases target `.MainActivity`; Void remains a separate workspace activity.
- The existing browser shell retains the app's account, sync, tabs, downloads, settings, and updater entry points.

The two engines have separate website data stores. Cookies, Web Storage, IndexedDB, and website sessions are not automatically interchangeable between GeckoView and Android WebView. Do not promise that a login in one context will be available in the other.

## Maintenance requirements

- Keep GeckoView dependencies current and review Mozilla release notes before upgrades.
- Test regular-tab navigation, back/forward, permissions, file selection, downloads, popups, media, and app lifecycle after engine changes.
- Test Void website cards separately because they use Android System WebView.
- Preserve browser metadata, account state, user preferences, and existing app data during upgrades.
- Keep engine-specific crash and diagnostic logging sanitized.
- Run Android CI and device-level smoke tests before publishing a release.

## Remaining verification

This status page records the architecture visible in the current source tree. It does not claim that every browser feature has perfect parity with every other Android browser or that every device/website combination has been tested. Track concrete gaps as individual issues with reproducible steps and identify the affected context: regular tab or Void card.
