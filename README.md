# Rustite

**An Android browser with a second place to put the web.**

[![Android](https://img.shields.io/badge/platform-Android%208.0%2B-3ddc84?logo=android&logoColor=white)](#getting-started)
[![License: GPL v3](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
[![Development](https://img.shields.io/badge/status-experimental-orange)](#project-status)

Rustite brings a conventional browser and a spatial workspace into one Android app. Use regular tabs for everyday browsing, or move pages into **Void**, a board where websites, notes, and images can live side by side. Around those two surfaces is a growing ecosystem of account features, security diagnostics, an authenticator, and a verified component marketplace.

> **Project status:** Rustite is independent, experimental software under active development. It is not a finished replacement for every browser workflow. Expect rough edges, changing features, and device-specific behavior. Back up important data before testing.

## Start here

- **[Download Rustite](https://github.com/mohammedlway3-coder/Rustite/releases)** · Android APK releases
- **[Explore the source](https://github.com/mohammedlway3-coder/Rustite)** · Kotlin, Rust, issues, commits, and build workflows
- **[Feature tour](https://mohammedlway3-coder.github.io/Rustite/features.html)** · What the app can do
- **[Engineering notes](https://mohammedlway3-coder.github.io/Rustite/engineering.html)** · Architecture and storage boundaries
- **[Security overview](https://mohammedlway3-coder.github.io/Rustite/security.html)** · Sentinel, local protections, and limitations
- **[Roadmap](https://mohammedlway3-coder.github.io/Rustite/roadmap.html)** · Current direction, not delivery promises
- **[Report a bug or suggest a feature](https://github.com/mohammedlway3-coder/Rustite/issues)**

## Build with Rustite

The Local API protocol and its security model are documented in [`docs/developer/LOCAL_API.md`](docs/developer/LOCAL_API.md). The protocol validator is being added ahead of the broker, extension runtime, and companion-app SDK. The documented transport is a design contract, not a currently shipped endpoint.

## The idea: browser + workspace

### 1. Regular browser

The main browser uses **Mozilla GeckoView**. It provides the familiar tab-based browsing experience, with features including:

- Tab groups, a searchable tab overview, and recently closed-tab restoration.
- Multiple browser windows, split-screen browsing, and a floating pop-up browser.
- Downloads, address/search navigation, and browser controls.
- QR-code detection and authenticator provisioning support.
- Rustite Relay, which can send a page link to the inbox shared by your own signed-in devices.
- A Developer Console for inspecting local diagnostic events.
- Browser-to-Void handoff: pin a page into the workspace without losing the regular browser flow.

### 2. Void workspace

**Void** is a spatial board rather than another tab list. Arrange useful parts of the web and your own material in one workspace:

- Live website cards, plus note and image cards.
- Moveable and resizable cards, board navigation, zoom, and connected workspace items.
- Docker containers that can group website cards into separate browsing profiles.
- Searchable card finding and a fit-all-cards view.
- Website-card Back, Forward, Reload, loading progress, and one-tap handoff to regular browser tabs.
- Persistent workspace state and encrypted `.void` export/import, including workspace assets.

Void website cards use **Android System WebView**. They do not use the same engine or site-data store as regular GeckoView tabs.

### Why two browser engines?

Rustite deliberately uses different Android web runtimes for different surfaces:

| Surface | Engine | What that means |
| --- | --- | --- |
| Regular browser tabs | Mozilla GeckoView | Main browser engine and tab experience |
| Void website cards | Android System WebView | Embedded website cards, with provider-dependent behavior |

A website may work in one surface and behave differently in the other. When reporting a browser issue, say whether it happened in a **regular tab**, a **Void website card**, or both. This one detail can save a lot of debugging time.

## The Rustite ecosystem

Rustite is being developed as more than a single browser screen. Its surrounding systems have distinct jobs and trust boundaries.

### Rustite account and cloud services

Rustite uses Firebase Authentication for account identity and Cloud Firestore for supported account-linked cloud features and sync. **Relay** uses the account inbox to move page links between Rustite devices signed in to the same account. It is not currently a public, user-to-user messaging service, and it does not transmit a full webpage.

Cloud features require network access and a signed-in account. Do not assume that every local browser profile, cookie, password, or piece of workspace data is uploaded or synchronized. Check the feature's own description and the app's current settings.

### Authenticator

The built-in authenticator supports time-based one-time passwords (TOTP), including supported provisioning QR codes and manual setup. Its local vault uses Android Keystore-backed encryption. Authenticator setup QR codes and secret keys are credentials: never share them in screenshots, issues, or messages.

### Sentinel and Rustite Fortress

**Sentinel** provides local, read-only security and health diagnostics. Its checks include selected package identity and signer metadata, security flags, permissions, authenticator-vault readability, recent Rustite errors, and storage health. It reports coverage limits rather than claiming that a clean scan proves a device is safe.

**Rustite Fortress** is the broader reliability and security workstream: improving diagnostics, storage accounting, crash visibility, and safe recovery. It is a development direction, not a claim that Rustite can detect every malicious app or compromise.

### Rustite Marketplace and Rustite-Modules

The in-app Marketplace discovers independently published Android companion components from the separate **[Rustite-Modules repository](https://github.com/mohammedlway3-coder/Rustite-Modules)**.

The publishing pipeline is designed around review and verifiable provenance:

1. A publisher contributes a module manifest and versioned artifact.
2. Automated checks validate the submission's structure and artifact hash.
3. A maintainer reviews and accepts the change.
4. A maintainer-controlled workflow signs the accepted metadata and rebuilds the catalog.
5. Rustite verifies the signed catalog and module metadata before offering the artifact.
6. Android's own installer handles APK installation and asks the user for approval.

Signatures and hashes help establish provenance and file integrity. They do **not** prove that a component is harmless. Third-party modules are independently created software and should be reviewed before installation. Web components may appear in metadata, but they do not currently run in a restricted execution environment.

Read the [Marketplace publishing and security guide](docs/MARKETPLACE.md).

### Developer tools and Root Mode

Rustite includes a local Developer Console and a gated Developer category with advanced diagnostics and a **Root Mode control centre**.

Here, “Root Mode” means deeper administration of Rustite and its supported components. It does **not** grant Android root access, escape Android's application sandbox, or bypass operating-system permissions. Operations that need Android-level authority still rely on Android's own system interfaces and permission model. Some views are diagnostic or read-only; available controls depend on the component and Android version.

Developer features can affect app stability or data. Read the in-app terms and warnings before enabling them.

## Getting started

### Requirements

- Android 8.0 (API 26) or newer.
- Internet access for normal browsing and online features.
- A matching APK for your device's CPU architecture.
- A Rustite account for account-linked cloud features such as Relay.

### Install

1. Open [GitHub Releases](https://github.com/mohammedlway3-coder/Rustite/releases).
2. Choose the latest release and the APK matching your device ABI.
3. Review the release notes and install the APK through Android.
4. Launch Rustite and explore the browser and Void workspace.

| APK architecture | Typical device |
| --- | --- |
| `arm64-v8a` | Most modern Android phones and tablets |
| `armeabi-v7a` | Older 32-bit ARM devices |
| `x86` | Some older x86 Android devices or emulators |
| `x86_64` | 64-bit x86 Android emulators or devices |

If you are unsure which architecture your device uses, check its system information rather than guessing. Rustite is distributed through GitHub Releases and is not currently documented as a Google Play release. Only install builds you are comfortable testing.

## What feedback is useful?

Rustite needs real-world testing, especially from people who know Android, browser engines, security, and accessibility. Specific criticism is welcome. The goal is to find what breaks and improve it, not to pretend every feature is finished.

Good areas to investigate:

- **Web compatibility:** pages that fail, render incorrectly, or behave differently across browser engines.
- **Tabs and sessions:** restoration, groups, multiple windows, split-screen, and lifecycle behavior.
- **Void:** website cards, profiles/containers, gestures, workspace persistence, and encrypted export/import.
- **Authentication:** sign-in flows, account continuity, and Relay between the same account's devices.
- **Downloads and media:** file handling, interrupted downloads, playback, camera/microphone prompts, and permissions.
- **Performance:** startup, memory use, battery use, scrolling, and lower-end devices.
- **Security:** permission boundaries, module verification, storage handling, and unexpected data exposure.
- **Usability:** confusing controls, accessibility gaps, and workflows that take too many steps.

### Bug report checklist

Open a [GitHub Issue](https://github.com/mohammedlway3-coder/Rustite/issues) and include what you can:

- Rustite version/build number.
- Android version and device model.
- **Where it happened:** regular browser tab / Void website card / settings / authenticator / Marketplace / other.
- Website or page, if safe to share.
- What you were trying to do.
- Short, repeatable steps.
- Expected result and actual result.
- Whether it happens every time or intermittently.
- Sanitized screenshots or error messages, if useful.

Never post passwords, authentication tokens, session cookies, authenticator secrets, private browsing data, or personal information. For security-sensitive findings, use the private reporting route described in [SECURITY.md](SECURITY.md), rather than publishing exploit details in a public issue.

## Technology

| Layer | Technology | Responsibility |
| --- | --- | --- |
| Android application | Kotlin | UI, lifecycle, app integration, and feature orchestration |
| Main browser engine | Mozilla GeckoView | Regular browser tabs |
| Void website runtime | Android System WebView | Embedded website cards |
| Native component | Rust + JNI | Selected native/platform operations |
| Account services | Firebase Authentication + Cloud Firestore | Identity and supported cloud features |
| Marketplace trust | Ed25519 signatures + SHA-256 verification | Authenticating catalog/metadata and checking artifact integrity |
| Android packaging | Gradle + GitHub Actions | Build, validation, and release automation |

Rust is used where native functionality is appropriate. The project is not claiming that every operation is Rust-powered; performance work should be guided by measurement rather than language fashion.

## Build from source

The Android project lives in `android/`.

Requirements:

- JDK 17.
- Android SDK and the platform/build tools required by the project.
- Gradle 9.6.0, as used by Android CI.

Build a debug APK from the repository root:

```bash
gradle :app:assembleDebug
```

Expected output:

```text
android/app/build/outputs/apk/debug/app-debug.apk
```

Release builds require signing credentials supplied by the release environment. Never commit signing keys, passwords, Firebase service credentials, or other secrets to source control.

## Project status and direction

Current development themes include:

- **Browser reliability:** session persistence, engine lifecycle, updater behavior, and clear GeckoView/WebView boundaries.
- **Rustite Fortress:** better local diagnostics, storage accounting, crash visibility, and safe recovery.
- **Marketplace maturity:** clearer component inventory, verification visibility, and safer user-controlled management.
- **Account usefulness:** practical continuity features built around supported cloud sync.
- **Rust performance:** move suitable operations into Rust when profiling shows a measurable benefit.
- **Better documentation:** make features, limitations, architecture, and contribution paths easy to understand.

The [public roadmap](https://mohammedlway3-coder.github.io/Rustite/roadmap.html) describes direction, not guaranteed delivery dates. The repository's current code, release notes, and issue tracker are the source of truth for what is actually shipped.

## Project links

- [Rustite project website](https://mohammedlway3-coder.github.io/Rustite/)
- [Rustite-Modules ecosystem repository](https://github.com/mohammedlway3-coder/Rustite-Modules)
- [All releases](https://github.com/mohammedlway3-coder/Rustite/releases)
- [Issues and feature requests](https://github.com/mohammedlway3-coder/Rustite/issues)
- [Discussions](https://github.com/mohammedlway3-coder/Rustite/discussions)
- [Build history](https://github.com/mohammedlway3-coder/Rustite/actions)
- [Security policy](SECURITY.md)
- [License](LICENSE)

---

Rustite is built in the open. Try it, inspect it, question its design, and tell us where it falls short. A reproducible bug report or a thoughtful technical critique is a contribution.
