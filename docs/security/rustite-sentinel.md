# Rustite Sentinel

## Purpose

Sentinel is Rustite's local Security Centre. Its first implementation is a read-only diagnostic scan of the Rustite installation. It is designed to report evidence and limitations clearly rather than label an incomplete scan as a clean bill of health.

## First implementation

The initial Deep Scan checks:

- Rustite's installed package identity and version through Android Package Manager.
- Whether Android returns current APK signing-certificate metadata, including SHA-256 fingerprints.
- Whether the installed package is marked debuggable, allows Android backup, or opts into cleartext traffic.
- Whether the base and split APK paths reported by Android exist.
- Whether Rustite's declared camera and microphone permissions are currently granted.
- Whether the local Android Keystore-backed authenticator vault can be authenticated and read without changing it.

Android Package Manager verifies APK signatures as part of installation. The first Sentinel release reports the signer metadata Android exposes, but it does not yet compare that certificate against an independently pinned Rustite release certificate. The fingerprint is diagnostic evidence, not a standalone proof that the APK came from the expected release pipeline.

## Explicit limitations

The scan does not:

- Inventory every other installed Android application.
- Rescan all installed Marketplace APKs or prove that a module is harmless.
- Inspect website contents, browser history, passwords, authenticator secrets, or user documents.
- Independently validate every cached update manifest, delta patch, or release artifact.
- Prove that a large browser profile is corrupt. GeckoView and WebView directories can contain both persistent website data and engine-managed resources, so reported sizes are diagnostic context only.
- Detect Android process crashes that Rustite was unable to record in its own diagnostic history.
- Detect every form of runtime compromise, exploit, malware, or malicious behavior.

Marketplace publisher signatures, manifest hashes, APK hashes, package identity, and publisher signing-certificate checks remain enforced by the Marketplace installation flow. Storage checks do not automatically delete, relocate, or rewrite browser profiles or user data. Sentinel's installed-module inventory and post-install verification are future work.

## Safety behavior

The scan is read-only. It does not uninstall applications, revoke Android permissions, delete files, reset encryption keys, clear browser data, or automatically disable modules. A warning is evidence to investigate, not permission to destroy user data. Any future quarantine, disable, recovery, or uninstall workflow must explain the action and require explicit confirmation.

## Planned development

1. Add an inventory of Rustite-managed Marketplace components and revalidate their recorded package identity, publisher certificate, and integrity metadata.
2. Verify update metadata and locally cached update artifacts against the same trust roots used by the updater.
3. Add a tamper-evident local security history that avoids storing secrets or full URLs.
4. Add explicit remediation guidance and safe quarantine/disable controls for Rustite-managed components.
5. Design recovery around Android's package installer and verified same-package/same-signing-certificate updates. Android requires user/system approval for installation and uninstallation; Sentinel must not claim it can silently replace or remove Rustite.

