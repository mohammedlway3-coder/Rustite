# Rustite Marketplace

The Marketplace UI lives in Rustite. Community module submissions and release artifacts live in the separate public [Rustite-Modules repository](https://github.com/mohammedlway3-coder/Rustite-Modules).

## How discovery works

- The Marketplace fetches the signed `index.json` from Rustite-Modules.
- Refreshing the Marketplace fetches the latest index again, discovering newly approved modules and newer versions.
- Each index entry points to one signed module manifest and includes its exact SHA-256.
- The manifest points to that module's versioned artifact inside Rustite-Modules.
- Downloading a module fetches only that artifact, not the whole repository.

## Community publishing flow

1. A developer forks Rustite-Modules.
2. They add or update only their own `modules/<module-id>/` directory, including a manifest and versioned release artifact.
3. They open a pull request against `main`.
4. GitHub Actions validates the module ID, manifest fields, artifact path, file size, and SHA-256.
5. A maintainer reviews and merges the pull request.
6. A maintainer-controlled GitHub Actions workflow signs the accepted manifests and rebuilds the signed index.
7. Rustite discovers the module on the next refresh.

The repository's `CONTRIBUTING.md` and `module.schema.json` define the submission contract.

## Trust and security

The Ed25519 root key remains controlled by the Rustite maintainer and its public key is pinned in the Rustite app. Third-party developers never receive the private key. The signed index authenticates the approved module list; signed manifests authenticate module metadata; artifact SHA-256 checks protect the downloaded bytes. Android APK package, version, and signing-certificate identity are checked before Android's installer is opened.

A signature proves approved provenance and integrity, not that software is harmless. Rustite does not silently install APKs. Users still approve installation through Android.

The signing workflow expects a repository Actions secret named `RUSTITE_MARKETPLACE_PRIVATE_KEY_PEM`, containing the PEM private key. Keep that secret private and never commit the key.

## Current scope

- Android companion-app packages are supported.
- Web components may be described in metadata but cannot yet execute in a restricted runtime.
- Downloads are full artifacts; delta updates are not implemented.
- Firebase identity hand-off and COMMS-O1 integration are not part of this system.


## Marketplace terms acknowledgement

The acknowledgement is versioned. The Android app stores a local key derived from `MARKETPLACE_TOS_VERSION` and syncs the current version plus a server timestamp to the signed-in user's Firestore document. The rules accept a new acknowledgement only when the version matches and the timestamp equals `request.time`; once the current version is recorded, clients cannot change or remove those fields while the account document exists. Account deletion remains separately governed by the account lifecycle.

When the Marketplace terms change, increment `MARKETPLACE_TOS_VERSION` in `MarketplaceTermsAcknowledgement.kt` and update the matching version literal in `firestore.rules`. This forces a fresh acknowledgement instead of silently reusing an older version.
