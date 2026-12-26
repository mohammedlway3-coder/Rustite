# Rustite Ecosystem Architecture

**Status: proposal / host-side foundation.** This document defines the first host-side contract for a modular Rustite ecosystem. It does not claim that the Store, component manager, or COMMS-O1 integration is implemented.

## Product model

Rustite is the host platform. Users install Rustite Browser first, then discover optional components through a future in-app Store/Downloader. Components have independent identities, versions, compatibility requirements, permissions, and release artifacts.

The initial component classes are:

1. **Web component**: web content hosted by Rustite in a constrained WebView or browser surface. It does not receive arbitrary native access. JavaScript bridges are disabled by default and any bridge must expose a narrow, reviewed capability API.
2. **Android companion app**: an independently packaged Android application. Rustite can discover whether it is installed and open it through an explicit, documented app-to-app contract. Android owns the actual installation confirmation and package lifecycle.

A future third category, **core-integrated capability**, may be appropriate for functionality that must run inside the Rustite process. Such functionality ships as part of a normal signed Rustite APK update, not as downloaded executable code.

## Android installation boundary

Rustite's current updater is an APK updater. It downloads a full Rustite APK or applies the existing `RUSTDLT1` binary delta to a matching installed Rustite APK, verifies hashes and the Rustite signing certificate, then launches Android's package installer.

That updater is not a generic plugin loader. The ecosystem must not assume that an APK delta can be applied to an unrelated package.

For an Android companion app:

- First installation uses the complete APK. There is no installed base APK from which to apply a delta.
- Later delta updates are eligible only when the installed package name, version code, base APK SHA-256, ABI (where relevant), and signing-certificate identity match the manifest.
- The reconstructed APK must match its declared SHA-256 and expected package identity. Android's package installer must still validate the APK signature and obtain user approval.
- If any precondition fails, discard the delta and offer a full APK download instead.
- Rustite must never silently install, replace, or downgrade another app.
- A component update must not modify Rustite's own `latest.json`, release version, or updater state.

Do not dynamically load downloaded DEX/JAR files or native libraries from writable component directories into the Rustite process. That creates a fragile security boundary and is not the Android add-on model we should build around.

## Component manifest

Each published component has a versioned JSON manifest conforming to [manifest.schema.json](components/manifest.schema.json). The manifest describes:

- Stable component ID and display metadata.
- Publisher identity and semantic component version.
- Component type (`web_component` or `android_app`).
- Minimum/maximum Rustite compatibility and minimum Android API.
- Declared capabilities/permissions.
- Full artifact URL, exact byte size, SHA-256, and, for APKs, package name and signing-certificate SHA-256.
- Optional delta artifacts, each tied to one exact source version and source APK hash.
- An Ed25519 signature and key ID.

The registry/catalog is a separate signed index that points to component manifests. The Store must verify the catalog signature before trusting manifest URLs, then verify each manifest signature before displaying install actions. Artifact SHA-256 checks detect corruption and mismatches; hashes alone do **not** authenticate a publisher. Public verification keys must be pinned in a Rustite release, and key rotation must be an explicit, reviewable process.

Signatures should cover a documented canonical JSON representation with the signature object omitted. The implementation must use one canonicalization library/specification and include test vectors. It must not sign arbitrary pretty-printed JSON bytes whose key order or whitespace can change.

## Component lifecycle

The future host-side component manager should expose these states:

- `available`: listed in a verified catalog.
- `incompatible`: Rustite or Android version requirements are not met.
- `not_installed`: compatible component is not present.
- `download_ready`: full artifact or eligible delta has been downloaded and verified.
- `awaiting_user_install`: Android system installer has been opened.
- `installed`: installed package identity and version match the manifest.
- `update_available`: a newer compatible manifest version exists.
- `failed`: verification, download, or installation hand-off failed.

The Store should not mark an APK as installed merely because a download completed or an installer intent was launched. On return to the app, query PackageManager and verify the package/version/signing certificate again.

## Shared Rustite account

Rustite already owns the user's Firebase Authentication session and Firestore-backed account data. Components should consume narrowly scoped host capabilities rather than independently asking the user to create a second Rustite account.

For COMMS-O1, the desired boundary is:

- Rustite Core remains the authority for the signed-in account state.
- COMMS-O1 receives only the minimum identity assertion it needs through a reviewed app-to-app authentication hand-off.
- Never place Firebase refresh tokens, long-lived credentials, or unrestricted ID tokens in intents, deep links, logs, clipboard content, or component manifests.
- Prefer short-lived, audience-restricted, one-time exchange credentials issued by a trusted backend. Bind them to the component identity and expire/reject replay.
- Firestore and Storage access must still be enforced by backend security rules. Hiding credentials in the client is not an authorization boundary.

The exact authentication hand-off is intentionally not frozen until the COMMS-O1 repository has been audited and both projects agree on the contract.

## COMMS-O1 account handoff

The first account bridge uses Firebase Authentication as the canonical identity and Firestore as the trusted one-time handoff store:

1. Rustite requires a signed-in, email-verified Firebase user.
2. Rustite calls `createCommsO1ExchangeCode` for `dev.rustite.comms-o1`.
3. The callable stores only SHA-256(code), the Firebase UID, component ID, expiry, and single-use state in `commsO1ExchangeCodes`. The raw 256-bit code is returned only to Rustite and passed in an explicit launch intent to package `org.comms.o1`.
4. COMMS-O1 redeems the code through `redeemCommsO1ExchangeCode`. The backend atomically consumes it and returns a Firebase custom token for the same UID, with a component claim.
5. COMMS-O1 signs in with that custom token. Rustite ID tokens, refresh tokens, passwords, and service credentials are never passed to the component.

The exchange expires after 90 seconds and is single-use. Firestore client rules deny direct access to the exchange collection; only trusted Cloud Functions use the Admin SDK. The redeem callable is unauthenticated because the component has not signed in yet, so its only credential is the unguessable one-time code. Add Firebase App Check enforcement once both Android apps have App Check configured. A production release must also define sign-out/session revocation behavior and the public profile/contact schema before enabling account discovery.

## COMMS-O1 first integration target

COMMS-O1 should initially be treated as an **Android companion app**, not a dynamically loaded Rustite plugin. Its manifest must identify its actual Android application ID and release signing certificate once those values are confirmed from its build configuration and release process.

Rustite's Store can then:

1. Display COMMS-O1 only from a verified catalog.
2. Check Rustite/Android compatibility and declared capabilities.
3. Download and verify its full APK for first installation.
4. Hand the APK to Android's package installer.
5. Detect the installed app and expose an Open action.
6. For future updates, use a component-specific delta only when the exact installed base matches; otherwise use the full APK.

Do not list planned messaging, voice, or encryption capabilities as available until the COMMS-O1 implementation and security review support those claims.

## Suggested implementation phases

1. **Contract (current):** manifest schema, trust model, component types, and Android installation boundary.
2. **Catalog and Store UI:** fetch and verify a signed catalog; show component details and compatibility; no installation until verification is complete.
3. **Generic artifact pipeline:** bounded downloads, SHA-256 verification, APK package/signature inspection, full-download fallback, and delta reconstruction for exact matching bases.
4. **Companion lifecycle:** launch detection, update state, uninstall detection, and user-visible failure/retry states.
5. **COMMS-O1 integration:** agree on app ID, manifest, capability list, authentication hand-off, and release signing identity.
6. **More components:** add web components and other companion apps using the same contract.

## Non-goals for the first release

- Silent APK installation.
- Downloading arbitrary executable code and loading it into Rustite.
- Sharing Firebase secrets directly between apps.
- Automatically granting microphone, camera, contacts, or notification permissions.
- Treating an unsigned catalog or a plain checksum as trusted publisher authentication.
- Coupling component version numbers to Rustite's browser version.

## Open decisions before shipping

- Official catalog hosting and signing-key custody/rotation.
- COMMS-O1 application ID, signing-certificate fingerprint, and minimum Rustite API version.
- Whether component APKs are published as GitHub Releases assets or through another artifact host.
- Whether web components are in-scope for the first Store release.
- Exact short-lived account hand-off protocol and backend enforcement.
