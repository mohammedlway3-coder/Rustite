# Rustite Sentinel

## Purpose

Sentinel is Rustite's local Security Centre. Its scan is read-only and reports evidence and coverage limits rather than treating an incomplete scan as a clean bill of health.

## Rustite checks

The Deep Scan checks:

- Rustite package identity, version, and Android-reported signing-certificate fingerprints.
- Debuggable, backup, and cleartext-traffic flags.
- Presence of Android-reported base and split APK paths.
- Declared camera and microphone permission state.
- Readability of the encrypted local authenticator vault without displaying secret values.
- Sanitized local diagnostic error counts and storage health.

Android Package Manager verifies APK signatures during installation. The current Sentinel fingerprint is diagnostic evidence and is not an independently pinned release-key verification.

## First-party companion challenge

Sentinel knows the five first-party companion package/component pairs:

- Device Observatory: `dev.rustite.companion.deviceobservatory`
- QR Studio: `dev.rustite.companion.qrstudio`
- File Pilot: `dev.rustite.companion.filepilot`
- Voice Notes: `dev.rustite.companion.voicenotes`
- Network Observatory: `dev.rustite.companion.networkobservatory`

For each installed package, Sentinel:

1. Reads the installed package's signing certificate and compares its SHA-256 digest with Rustite's installed signer.
2. Skips the ping if the package is missing or its signer does not match.
3. Sends an explicit, signature-permission-protected ordered broadcast to the expected receiver with a fresh 192-bit random nonce.
4. Waits up to two seconds for the module to answer.
5. Verifies the response protocol, exact nonce, package name, component ID, and a positive version code.
6. Only after a valid response, reads Android package metadata for enabled state, debuggable/backup flags, and base APK path presence.

A missing, unresponsive, signer-mismatched, or invalid-response module is reported distinctly. Sentinel does not continue its follow-up package checks for that module. The ping is a liveness and identity challenge, not a malware scan and not proof that the module is harmless.

The responder is included in the shared companion SDK and declared by each of the five companion apps. The receiver requires Rustite's signature-level `dev.rustite.permission.LOCAL_API` permission. Android package visibility is explicitly limited to the known first-party companion package names.

## Explicit limitations

The scan does not:

- Inventory or audit every third-party Marketplace module or every installed Android application.
- Execute module code, inspect module-private files, or inspect website content, browser history, passwords, authenticator secrets, or user documents.
- Prove that a responding module is benign or detect every runtime exploit, compromise, or malicious behavior.
- Independently validate every cached update manifest, delta patch, or release artifact.
- Independently pin the Rustite release signing certificate.
- Prove that a large browser profile is corrupt. GeckoView and WebView directories can contain persistent website data and engine-managed resources.

Marketplace publisher signatures, manifest hashes, APK hashes, package identity, and publisher signing-certificate checks remain enforced by the Marketplace installation flow. Storage checks do not automatically delete, relocate, or rewrite browser profiles or user data.

## Safety behavior

The scan is read-only. It does not uninstall applications, revoke Android permissions, delete files, reset encryption keys, clear browser data, or automatically disable modules. A warning is evidence to investigate, not permission to destroy user data. Any future quarantine, disable, recovery, or uninstall workflow must explain the action and require explicit confirmation.

## Planned development

1. Extend module inventory to third-party Marketplace packages using the installed catalog's trusted package and signer metadata.
2. Verify update metadata and locally cached update artifacts against the same trust roots used by the updater.
3. Add a tamper-evident local security history that avoids storing secrets or full URLs.
4. Add explicit remediation guidance and safe quarantine/disable controls for Rustite-managed components.
5. Design recovery around Android's package installer and verified same-package/same-signing-certificate updates.
