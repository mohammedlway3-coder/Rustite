# Rustite

**Rustite is an experimental Android browser with a second space called Void: a visual workspace for collecting websites, notes, and images.**

This is an independent, actively developed project. It is built for Android phones and tablets, and feedback from browser developers and everyday users is very welcome. In particular, I want honest reports about rough edges, missing browser features, compatibility problems, and design decisions that do not make sense.

> **Project status:** Experimental and under active development. Expect bugs and incomplete edges. Please back up important data before testing.

## What is Rustite?

Rustite has two connected experiences:

- **Browser:** a tabbed web browser powered by Mozilla GeckoView.
- **Void:** a visual, card-based workspace. Website cards use Android WebView, while the main browser uses GeckoView.

## The Rustite ecosystem (planned)

Rustite is being designed as a platform that users can expand with independently versioned components. The long-term direction is a built-in Store/Downloader where users can discover optional tools such as COMMS-O1 without every feature having to ship inside the browser APK.

This is a **planned direction, not a currently available Store or add-on installer**. Android installation rules shape the design:

- Web-based components can be hosted by Rustite in a restricted environment with explicit capabilities.
- Native Android components must be distributed as separately signed APKs and installed through Android's system installer with the user's approval.
- The first installation of a companion APK needs its full APK. Later updates may use a delta only when the installed base version and hash match.
- Rustite will verify signed component metadata, artifact hashes, package identity, compatibility, and declared permissions before offering installation.
- Components will have independent versions and release channels. They will not be allowed to silently load arbitrary executable code into Rustite.

The current architecture proposal and manifest contract are documented in [docs/ECOSYSTEM_ARCHITECTURE.md](docs/ECOSYSTEM_ARCHITECTURE.md). The component manifest schema is in [docs/components/manifest.schema.json](docs/components/manifest.schema.json).

### Browser features

- Tabbed browsing, side-tab visibility controls, and recently closed-tab restoration.
- Browser windows, split-screen browsing, and a floating pop-up browser.
- Downloads.
- Rustite Relay: send a page link to the inbox shared by your own signed-in devices, then open or remove it on another device.
- Developer console and keyboard shortcuts.
- Address/search navigation and the usual browser navigation controls.
- Rust-backed native filesystem scanning and budget-aware cleanup for Rustite-owned temporary files.\n- Built-in update delivery for supported device architectures.

### Void workspace

Void is a board for arranging web content and personal workspace items:

- Website cards.
- Notes and image cards.
- Docker containers that can group website cards into isolated browsing profiles.
- Moveable/resizable cards and connections between workspace items.
- Encrypted .void workspace export and import, including workspace assets.

The .void format is Rustite's own encrypted workspace format. Keep a separate backup of anything important while the feature is evolving.

## Download

**[Get Rustite from GitHub Releases](https://github.com/mohammedlway3-coder/Rustite/releases)**

Rustite is distributed as Android APKs. Releases may contain separate APKs for these CPU architectures:

| APK architecture | Typical device |
| --- | --- |
| arm64-v8a | Most modern Android phones and tablets |
| armeabi-v7a | Older 32-bit ARM devices |
| x86 | Some older x86 Android devices/emulators |
| x86_64 | 64-bit x86 Android emulators/devices |

Choose the APK matching your device's ABI. If you are unsure which one your device needs, check its system information before installing. Do not install an APK just because its filename looks familiar.

### Requirements

- Android 8.0 (API 26) or newer.
- Internet access for normal browsing and online features.
- A verified Rustite email account and Firestore access for cloud sync and Rustite Relay. Relay currently sends links between devices signed in to the same account; it does not send pages to other users.

Rustite is not currently documented as a Google Play release. Install APKs only if you are comfortable testing software from GitHub Releases, and review Android's install confirmation before proceeding.

## Feedback wanted

This project needs real-world testing and informed criticism. If you are a browser engineer, Android developer, security-minded tester, or simply someone who uses browsers heavily, I would value your review.

Useful things to test and report:

1. **Compatibility:** sites that fail, render incorrectly, or behave differently from other Android browsers.
2. **Tabs and sessions:** tab restoration, multiple windows, split-screen, and background/foreground behavior.
3. **Downloads:** file types, interrupted downloads, and where files are saved.
4. **Media and permissions:** camera, microphone, playback, and permission prompts.
5. **Void:** website cards, Docker/profile behavior, card gestures, workspace persistence, and .void export/import.
6. **Performance:** startup, memory use, battery use, scrolling, and behavior on lower-end devices.
7. **Security and privacy:** anything that looks unsafe, confusing, or inconsistent with expected browser behavior.

### How to report a useful bug

Please open a [GitHub Issue](https://github.com/mohammedlway3-coder/Rustite/issues) and include as much of the following as you can. You do not need to know which browser engine is responsible.

- **Rustite version/build number:**
- **Android version:**
- **Device model:**
- **Where did it happen?** Regular browser tab / Void website card / Both / Not sure
- **Website or page:** Include the URL if it is safe to share.
- **What were you trying to do?**
- **Steps to reproduce:** List the actions that lead to the problem.
- **Expected result:** What did you think would happen?
- **Actual result:** What happened instead?
- **If it involved signing in:** Where did you start the sign-in flow, and where did you end up afterward? For example, did it return to the original page, open another page, show an error, or fail to return to the app?
- **Frequency:** Every time / Sometimes / Happened once
- **Evidence:** Screenshot, screen recording, or relevant error message, if available.

If you know which engine was involved, you can mention it, but please do not spend time trying to identify it. The location (regular tab or Void card) is the useful detail.

**Privacy:** Never post passwords, authentication tokens, session cookies, private browsing data, or personal information. Redact sensitive details from screenshots and recordings. For security-sensitive findings, avoid publishing exploit details in a public issue; contact the maintainer privately through GitHub first.

Blunt technical feedback is welcome. Specific, reproducible criticism is much more useful than a general “it is broken”.

## Building from source

The Android project is in android/.

### Requirements

- JDK 17.
- Android SDK with the platform/build tools required by the project.
- Gradle 8.9.

Build a debug APK from the Android project:

    gradle :app:assembleDebug

The output is:

    android/app/build/outputs/apk/debug/app-debug.apk

Release builds use signing credentials supplied through the release build environment. Do not put signing keys or passwords in source control.

## Technology

- Kotlin for the Android application.
- Mozilla GeckoView for the main browser engine.
- Android WebView for Void website cards.
- A small Rust native component for selected platform work.
- AndroidX libraries and Firebase services used by app features.

## Project links

- [Source code](https://github.com/mohammedlway3-coder/Rustite)
- [Releases](https://github.com/mohammedlway3-coder/Rustite/releases)
- [Bug reports and feature requests](https://github.com/mohammedlway3-coder/Rustite/issues)
- [Pull requests](https://github.com/mohammedlway3-coder/Rustite/pulls)

---

Rustite is a work in progress. The goal of sharing it is to learn what breaks, what feels awkward, and what deserves to be built next.
