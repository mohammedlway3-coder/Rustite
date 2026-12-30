# Rustite Fortress: authenticator security design

## Scope

Rustite has two distinct authenticator capabilities:

1. A local TOTP vault that generates standards-based one-time codes for other services.
2. Two-factor authentication for the user's Rustite account.

These capabilities must remain separate. A local TOTP vault must never upload its seed material to Firebase or include it in ordinary account cloud-sync payloads.

## Local authenticator vault

The initial implementation is `RustiteAuthenticatorVault`.

- TOTP generation is isolated as a pure function and supports validated SHA-1, SHA-256, and SHA-512 parameters; newly added entries currently use the common 30-second, six-digit, SHA-1 profile.
- Secrets are stored in one authenticated AES-256-GCM encrypted payload.
- The AES key is generated and retained by Android Keystore.
- Ciphertext and IV are stored in private app preferences.
- Authentication/decryption failures fail closed. If ciphertext exists but its Keystore key is missing, reads fail without creating a replacement key or overwriting the ciphertext.
- Stored records are validated for entry count, identifier/label presence, supported algorithm, digit count, period bounds, and secret encoding before use.
- The vault is local-only. Device migration/export must be a separate explicit encrypted-backup feature, never ordinary Firestore sync.

The authenticator screen supports manual setup-key entry, camera scanning through Google Play services Code Scanner, and local QR decoding from gallery images using ZXing. The browser scans eligible page images, canvases, and inline SVG elements across the document, with retries after page load and scrolling. Raster images are decoded locally; inline SVG is rasterized through a bounded SVG parser that rejects active content and external references. Triple-tap inspection is also supported. Cross-origin raster images can still be unreadable when browser canvas security blocks pixel access. A small QR action opens authenticator provisioning in the local vault or offers a website QR destination in a new browser tab/Void card. Provisioning URIs are parsed and validated before the user confirms import. QR payloads are not logged, displayed as raw data, or sent to Firebase. Imported TOTP secrets are encrypted into the same Android Keystore-backed local vault. Gallery and page image input is size-limited and decoded locally. Clipboard copies are marked sensitive and are cleared after 30 seconds or when the activity pauses/destroys, but only if Rustite's unique clipboard entry is still present. The UI refreshes all visible TOTP codes from one vault read per tick rather than decrypting the vault once per account. Device-level clipboard, lifecycle, QR, and vault-corruption tests remain release gates. JVM regression tests currently cover RFC 6238 SHA-1/SHA-256/SHA-512 vectors, invalid parameters, strict provisioning URI parsing, and Base32 canonicalization.

## Rustite account two-factor authentication

Do not implement account 2FA by storing a TOTP seed in the `rustiteUsers/{uid}` Firestore document. Firestore is client-readable by the account owner and is not an appropriate secret store.

Account MFA must use Firebase Authentication's supported multi-factor APIs or a trusted server-side authentication service. Enrollment and sign-in challenges must be verified by the identity provider, with recovery flows and rate limiting. Never treat a client-side Boolean field as proof of MFA.

Before implementation, verify the exact Firebase Android SDK API support available in this repository's pinned Firebase BoM. Do not invent client APIs or emulate MFA with a Firestore flag.

## Threat model and release gates

- Local vault secrets are protected at rest; a compromised/unlocked app process can still access them while in use.
- Android Keystore key invalidation or unavailable keys must produce a recoverable error, not silent data loss.
- The app must not log TOTP seeds, provisioning URIs, recovery codes, or generated codes.
- The UI should hide codes in app switcher previews and avoid persistent clipboard copies.
- QR parsing accepts only `otpauth://totp/` provisioning URIs and validates issuer consistency, account label, Base32 secret, algorithm, digits, and period. HOTP and unsupported algorithms are rejected.
- Camera scanning uses the Google Play services Code Scanner UI and does not request Rustite's own camera permission. Gallery images are decoded on a worker thread with a 20 MiB input limit; only QR codes are accepted.
- TOTP verification must use constant-time comparison and rate limiting if used for account authentication.
- RFC 6238 test vectors are now present. Add direct Android Keystore vault corruption/tamper tests and device-level lifecycle tests before enabling the feature in a release.

## Current status

The encrypted local vault, manual-entry UI, camera QR scanning, gallery QR import, and browser/Void page QR actions are implemented in the current development branch. Strict TOTP URI/Base32 validation, batch code refresh, and ownership-aware clipboard clearing are included in the current maintenance work. Page scanning is limited by browser same-origin canvas protections, so some cross-origin images may require saving the image and using gallery import. Firebase account MFA remains unimplemented. The QR import, clipboard, and page-action flows still require Android-device testing before release.
