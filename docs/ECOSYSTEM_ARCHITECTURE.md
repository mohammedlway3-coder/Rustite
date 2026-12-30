# Rustite Marketplace Architecture

**Status:** The Android Marketplace uses the separate **Rustite-Modules** repository as its authoritative catalog and publishing source. The former in-repository catalog and signing helper are retired.

## Product model

Rustite is the host application. Community components are published in [Rustite-Modules](https://github.com/mohammedlway3-coder/Rustite-Modules) and discovered through the in-app Store.

Current component types:

- **Android companion app:** a separately packaged APK. Rustite verifies its signed metadata and artifact, inspects package identity and signing certificate, then hands it to Android's system installer. Android remains responsible for user approval.
- **Web component:** metadata is supported by the module index, but the current Android Store only lists and verifies these entries. It does not yet execute them in a restricted runtime. Runtime implementation is tracked in [issue #51](https://github.com/mohammedlway3-coder/Rustite/issues/51).

Core-integrated functionality must ship as part of a normal signed Rustite APK update. Rustite must not dynamically load downloaded DEX/JAR files or native libraries from writable component directories.

## Current trust chain

1. Rustite fetches the signed `index.json` from the Rustite-Modules repository over HTTPS.
2. The index's Ed25519 signature is checked against the public key pinned in the Rustite APK.
3. Each index entry identifies a signed module manifest and includes the manifest SHA-256.
4. Rustite downloads the manifest, checks its exact SHA-256, and verifies its Ed25519 signature.
5. Component type, required Rustite version, and manifest fields are validated before install actions appear.
6. For Android apps, the downloaded APK is checked against the signed artifact size and SHA-256. Rustite then inspects the package name, version code, and signing-certificate fingerprint.
7. The verified APK is passed to Android's package installer. Rustite never silently installs or replaces an app.

The app restricts Marketplace downloads to approved HTTPS hosts and validates redirect destinations. Hashes detect corruption and mismatches; signatures authenticate the approved publisher metadata. Never accept an unsigned index or manifest as trusted.

Signed JSON uses UTF-8 JSON with recursively sorted object keys, compact separators, and no whitespace. The signature field is omitted while computing the signature. Numeric values in signed metadata must be integers.

## Component lifecycle

The Store distinguishes available, incompatible, not installed, update available, downloaded/verified, awaiting Android approval, installed, and failed states. A completed download is not an installation. Installed package identity, version, and signing certificate are queried again when the Store resumes.

## Security boundaries

- No silent APK installation, downgrade, or replacement.
- No Firebase refresh tokens, long-lived credentials, or unrestricted account tokens in component manifests or intents.
- Component permissions are declarations, not automatic grants.
- Android permissions remain under Android's permission system.
- No arbitrary downloaded code is loaded into the Rustite process.
- HTML modules remain non-executable until the restricted runtime has a reviewed isolation and capability model.
- Marketplace terms acknowledgement is versioned and immutable for the current version while the account document exists.
- Catalog signing-key rotation must be an explicit, reviewable Rustite release.

## Publishing

1. A developer forks Rustite-Modules and changes only their own module directory.
2. They submit a pull request with a manifest and versioned artifact.
3. GitHub Actions validates the module ID, schema, artifact path, size, and SHA-256.
4. A maintainer reviews and merges the pull request.
5. A maintainer-controlled workflow signs approved manifests and rebuilds the signed index.
6. Rustite discovers the updated index on the next refresh.

The Ed25519 private key is stored only as the Rustite-Modules Actions secret `RUSTITE_MARKETPLACE_PRIVATE_KEY_PEM`. It is not stored in source control. The matching public key is pinned in the Rustite app. See [MARKETPLACE.md](MARKETPLACE.md) for contributor and publishing instructions.

## Retired implementation

The former `marketplace/catalog.json`, `marketplace/catalog.schema.json`, and `marketplace/sign_json.py` files belonged to an earlier in-repository catalog design. Repository-wide searches found no runtime or workflow consumers. The Rustite-Modules signed index is now the single source of truth, so those unused files have been removed to avoid two competing catalog formats.
