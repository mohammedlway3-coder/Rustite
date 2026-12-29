# Rustite Fortress: authenticator security design

## Scope

Rustite has two distinct authenticator capabilities:

1. A local TOTP vault that generates standards-based one-time codes for other services.
2. Two-factor authentication for the user's Rustite account.

These capabilities must remain separate. A local TOTP vault must never upload its seed material to Firebase or include it in ordinary account cloud-sync payloads.

## Local authenticator vault

The initial implementation is `RustiteAuthenticatorVault`.

- TOTP follows RFC 6238 with 30-second periods, six digits and HMAC-SHA1.
- Secrets are stored in one authenticated AES-256-GCM encrypted payload.
- The AES key is generated and retained by Android Keystore.
- Ciphertext and IV are stored in private app preferences.
- Authentication/decryption failures fail closed. The vault must not silently reset or overwrite unreadable data.
- The vault is local-only. Device migration/export must be a separate explicit encrypted-backup feature, never ordinary Firestore sync.

The first implementation is a storage and cryptographic foundation, not yet a user-facing authenticator screen. UI, QR provisioning, manual entry, secure clipboard handling, and RFC test vectors must be added and tested before release.

## Rustite account two-factor authentication

Do not implement account 2FA by storing a TOTP seed in the `rustiteUsers/{uid}` Firestore document. Firestore is client-readable by the account owner and is not an appropriate secret store.

Account MFA must use Firebase Authentication's supported multi-factor APIs or a trusted server-side authentication service. Enrollment and sign-in challenges must be verified by the identity provider, with recovery flows and rate limiting. Never treat a client-side Boolean field as proof of MFA.

Before implementation, verify the exact Firebase Android SDK API support available in this repository's pinned Firebase BoM. Do not invent client APIs or emulate MFA with a Firestore flag.

## Threat model and release gates

- Local vault secrets are protected at rest; a compromised/unlocked app process can still access them while in use.
- Android Keystore key invalidation or unavailable keys must produce a recoverable error, not silent data loss.
- The app must not log TOTP seeds, provisioning URIs, recovery codes, or generated codes.
- The UI should hide codes in app switcher previews and avoid persistent clipboard copies.
- QR parsing must validate issuer, account, algorithm, digits, period, and secret length; reject unsupported parameters.
- TOTP verification must use constant-time comparison and rate limiting if used for account authentication.
- Add RFC 6238 test vectors and tamper/corruption tests before enabling the feature in a release.

## Current status

The encrypted local vault foundation has been added. No UI or Firebase account MFA flow is enabled yet. Do not advertise either capability as available until the corresponding implementation and tests are complete.
