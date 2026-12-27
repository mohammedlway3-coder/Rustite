# Rustite Marketplace Architecture

**Status:** generic marketplace foundation restored. Catalog verification and Android companion-app installation are implemented. The restricted web-component runtime is a later phase.

## Product model

Rustite is the host platform. Users discover independently versioned components through the in-app Marketplace. Components have stable IDs, publisher identities, compatibility requirements, declared capabilities, and signed release metadata.

Supported manifest types:

- **Android companion app:** a separately packaged Android application. Rustite verifies its publisher metadata and artifact, then hands the APK to Android's system installer. Android remains responsible for installation approval.
- **Web component:** a hosted or packaged web experience. The manifest and catalog can describe it, but the current Android Marketplace build does not execute or install web components. A restricted runtime must be designed before enabling that action.

Core-integrated functionality must ship as part of a normal signed Rustite APK update. Rustite must not dynamically load downloaded DEX/JAR files or native libraries from writable component directories.

## Trust chain

1. Rustite fetches the Marketplace catalog over HTTPS.
2. The catalog's Ed25519 signature is checked against the public key pinned in the Rustite APK.
3. Each catalog entry points to a component manifest and includes its SHA-256.
4. Rustite checks the manifest hash and then verifies the manifest's Ed25519 signature.
5. Compatibility and component type are checked before install actions appear.
6. For Android apps, the downloaded APK is checked against the signed size and SHA-256, then its package name, version code, and signing-certificate fingerprint are inspected.
7. Android's package installer receives the verified APK and asks the user to approve installation or update.

Hashes detect corruption and mismatches. They do not authenticate a publisher. Never accept an unsigned catalog or manifest as trusted.

Signed JSON uses UTF-8 JSON with recursively sorted object keys, compact separators, and no whitespace. The signature field is omitted while computing the signature. Numeric values in signed metadata must be integers.

## Component lifecycle

The Marketplace distinguishes available, incompatible, not installed, update available, downloaded/verified, awaiting Android approval, installed, and failed states. A completed download is not an installation. Installed package identity, version, and signing certificate are queried again when the Marketplace resumes.

## Security boundaries

- No silent APK installation, downgrade, or replacement.
- No Firebase refresh tokens, long-lived credentials, or unrestricted account tokens in component manifests or intents.
- Component permissions are declarations, not automatic grants.
- Android permissions remain under Android's permission system.
- No arbitrary downloaded code is loaded into the Rustite process.
- Catalog signing-key rotation must be an explicit, reviewable Rustite release.

## Publishing

The catalog is hosted at `marketplace/catalog.json` in the Rustite repository. Component manifests can be hosted on HTTPS endpoints. The repository includes a signing helper at `marketplace/sign_json.py`. The private Ed25519 key is not stored in source control; only the public key is pinned in the app.

See [MARKETPLACE.md](MARKETPLACE.md) for publishing instructions.
