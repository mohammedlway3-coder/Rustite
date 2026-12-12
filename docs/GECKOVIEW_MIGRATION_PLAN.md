# GeckoView browser-shell migration

## Mission

Make GeckoView Rustite's production rendering engine while retaining the existing Rustite browser shell, account system, Firebase/Firestore integration, and user data. The prototype activity is a reference for GeckoView setup, not the production browser UI.

## Step 1: Engine and shell foundation

- Start from the current `main` browser shell and migrate its WebView-facing surface to a small browser-engine abstraction backed by GeckoView.
- Port navigation, page lifecycle, back/forward, address bar state, loading/error state, permissions, file selection, downloads, popups/new tabs, and safe external-protocol handling.
- Keep the existing browser UI and feature entry points. Do not switch the launcher until the integrated shell builds and core navigation is verified.
- Keep WebView available behind a temporary fallback/debug switch during migration.

## Step 2: Feature and account/data continuity

- Reconnect tabs, bookmarks, history, downloads, privacy controls, Google Lens entry points, Developer Console, and Void to the GeckoView-backed shell.
- Preserve local preferences and browser metadata in their existing stores; avoid destructive migrations or clearing app data.
- Verify Firebase Authentication and Firestore account flows using the existing Firebase configuration and security rules. Keep credentials and private configuration out of source control.
- Define cookie/session behavior explicitly. GeckoView's cookie store is not automatically interchangeable with Android WebView's data store; do not claim seamless website-login migration unless it is tested and supported.
- Add regression checks for account sign-in, Firestore reads/writes, app relaunch, and data retention.

## Step 3: Updater, release, and production cutover

- Update the updater's version metadata and APK selection/download logic for the ABI-specific GeckoView release artifacts; verify signature/install flow and rollback behavior.
- Update CI and tagged-release workflows to build, name, publish, and expose the correct APK artifacts for supported ABIs.
- Run build and device-level smoke tests for the integrated browser and account flows.
- Only after the checks pass, make GeckoView the default launcher engine and retire the temporary WebView fallback in a separate reviewed change.

## Guardrails

- Work on `integration/geckoview-browser-shell`; do not push directly to `main`.
- No wiping app data, Firebase users, Firestore documents, or existing preferences as part of engine migration.
- Do not silently hand OAuth/custom-scheme flows to another browser. Use explicit, provider-compatible callback handling and respect identity-provider embedded-browser policies.
- Treat feature parity, Firebase verification, updater verification, and release workflow success as cutover gates.
