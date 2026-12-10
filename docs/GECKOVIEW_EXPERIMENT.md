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

## ABI-aware update design

The app detects the ABI locally. GitHub Releases is an asset host, not a
device-detection service. The updater should:

1. Read `Build.SUPPORTED_ABIS` and select the first ABI for which Rustite
   publishes a compatible APK.
2. Fetch a release manifest containing a version code and an ABI-to-asset map.
3. Download only the matching APK asset, then verify its published SHA-256
   before handing it to Android's package installer.
4. Let Android's package installer enforce the existing application signing
   identity and version rules. Never install an update with a different
   signing certificate.
5. Fail closed when the manifest, ABI asset, checksum, or signature check is
   missing or inconsistent.

A future release manifest can look like:

```json
{
  "versionName": "1.3.0-gecko1",
  "versionCode": 23,
  "engine": "geckoview",
  "geckoviewVersion": "164.0.20261209033607",
  "assets": {
    "arm64-v8a": {
      "file": "Rustite-arm64-v8a.apk",
      "sha256": "..."
    },
    "armeabi-v7a": {
      "file": "Rustite-armeabi-v7a.apk",
      "sha256": "..."
    },
    "x86_64": {
      "file": "Rustite-x86_64.apk",
      "sha256": "..."
    },
    "x86": {
      "file": "Rustite-x86.apk",
      "sha256": "..."
    }
  }
}
```

Do not enable ABI APK splitting in the current publishing workflow yet. It
currently expects one `app-release.apk` output and publishes `latest.apk`.
The release workflow must first be changed to build, name, checksum, and publish
one artifact per ABI, plus a manifest. Until then, the app must keep using the
current universal APK delivery.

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
