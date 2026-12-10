# GeckoView engine experiment

This branch is an isolated GeckoView prototype. The existing WebView-based
MainActivity remains the production entry point while the new engine is tested.

## First spike

- Mozilla GeckoView is pinned through `geckoviewVersion` in
  `android/gradle.properties`.
- `GeckoViewPrototypeActivity` is a minimal single-session browser surface
  with address/search input, back, forward, and reload.
- `RustiteAbiSelector` selects the first ABI in Android's preferred
  `Build.SUPPORTED_ABIS` order that Rustite publishes.
- The prototype activity is not exported and is not the launcher activity.

## ABI-aware updater

The experiment branch now builds and publishes four standalone, signed APKs:
`arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86`. Each variant applies
an Android NDK ABI filter, so the APK contains the app plus GeckoView's native
engine for that ABI. The release workflow checks that `lib/<abi>/libxul.so`
is actually present before publishing.

The updater reads `Build.SUPPORTED_ABIS` in Android's preferred order and
selects the first ABI present in the manifest on the isolated `gecko-updates`
branch. It downloads that ABI's APK from the rolling `geckoview-latest`
GitHub Release, verifies its SHA-256, then opens Android's package installer.
Android enforces the existing app signing identity and version rules; the
updater does not bypass the system installer or silently install packages.

The manifest includes the Rustite version code, GeckoView version, ABI, asset
filename, HTTPS download URL, and SHA-256 for every published APK. The
experiment updater never reads or overwrites the production `updates` branch.

## Safe size reduction

Do not strip Gecko's networking, certificate validation, sandbox/process
isolation, JavaScript engine, media codecs, or other security/runtime
subsystems. First measure the APK and use supported Android build shrinking
and dependency analysis to remove only Rustite code/resources that are unused.
Any GeckoView-specific feature reduction must use a documented Mozilla API.

## Prototype limitations

This is not yet a complete browser integration. It does not migrate existing
tabs, history, bookmarks, downloads, Google Lens, Void, authentication flows,
or persistent WebView data. Those stay untouched until the prototype is built
and exercised on a real device.
