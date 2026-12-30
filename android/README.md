# Rustite Browser for Android

Rustite is an Android browser for phones and tablets. Regular browser tabs use Mozilla GeckoView. Website cards inside Void use Android System WebView.

## Build

Requirements:

- JDK 17.
- Android SDK platform 37.2.
- Android Build Tools 37.0.0.
- Gradle 9.6.0.

From this directory:

```sh
gradle :app:assembleDebug
```

The debug APK output is `app/build/outputs/apk/debug/app-debug.apk`.

## Browser behavior

- The launcher opens the regular browser shell in `.MainActivity`.
- Regular browser tabs are rendered by GeckoView.
- Void is a separate visual workspace; its website cards use Android System WebView.
- MainActivity and VoidActivity are declared resizable for Android multi-window layouts.
- The minimum supported Android version is Android 8.0 (API 26).
- The app targets SDK 35 and compiles against Android SDK 37.2.

When reporting a rendering or compatibility issue, include whether it occurred in a regular tab or a Void website card. The two contexts use different engines.

## App identity

- Display name: Rustite Browser
- Android application ID: `dev.rustite.browser`

## APK delta format

Rustite emits `RUSTDLT2` deltas with the installed base APK size and SHA-256, the reconstructed APK size and SHA-256, and bounded COPY/DATA operations inside a gzip stream. The Android patcher continues to accept legacy `RUSTDLT1` patches. Delta generation should be run with `--verify`; CI runs the round-trip and corruption regression suite in `scripts/test_apk_delta.py`.
