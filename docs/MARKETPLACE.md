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

On the first Marketplace entry, Rustite presents a non-dismissible three-sentence safety summary with a link to these terms. **Acknowledge** stores a write-once local boolean and timestamp; the app provides no reset control. The Developer Console displays the current flag state. **No Thanks** closes the Marketplace activity, returning to the activity that opened it. Opening the full terms returns the user to the summary before a decision can be made.

The acknowledgement is local to the current app installation. Clearing Rustite's app data or reinstalling the app can remove local preferences; it is not a tamper-proof legal signature or a server-side identity record.
