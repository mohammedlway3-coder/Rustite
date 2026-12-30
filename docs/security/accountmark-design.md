# Accountmark local credential store

## Scope

Accountmark is a local-only notebook for website usernames and passwords. It is separate from Rustite account credentials and from the TOTP authenticator vault. Accountmark records are not part of Firebase or Firestore synchronization.

## Storage and encryption

- The encrypted payload is stored in private application preferences.
- A random AES key is generated and retained by Android Keystore.
- Records are encrypted using AES-GCM with a fresh randomized IV for each write.
- The IV is stored with the ciphertext; the authentication tag is provided by GCM.
- The browser checks for an exact HTTPS hostname match before offering a saved login.
- Filling requires the user's Rustite browser-lock password. Rustite fills fields only after confirmation and does not submit the website form.

## Fail-closed behavior

The presence of encrypted records means an Accountmark key must already exist. If Android Keystore no longer provides that key, Accountmark must not silently create a replacement key and must not report the vault as empty. Reads and writes fail with an explanatory error while leaving the encrypted payload untouched.

Likewise, ciphertext authentication failures, malformed stored data, and failed preference commits must be surfaced as storage errors. Reads and saves both validate the existing payload before returning or replacing it, so damaged ciphertext is never converted into an empty list or silently overwritten.

A missing key can make the existing records unrecoverable on that device. Accountmark currently has no encrypted export/restore flow. Do not clear app data or delete the stored ciphertext while investigating a key error.

## Security boundaries and limitations

- AES-GCM protects records at rest and detects ciphertext modification.
- Android Keystore protects key material from ordinary preference-file access.
- While Rustite is running and the user has authorized autofill, plaintext credentials necessarily enter the app process and the selected website form fields.
- The browser lock is an additional in-app access gate; it does not make a compromised or already-unlocked app process trustworthy.
- Accountmark does not synchronize credentials, export them, or submit login forms automatically.
- The browser should offer credentials only for HTTPS pages and exact hostname matches, not parent-domain or sibling-subdomain matches.

## Maintenance requirements

- Preserve existing ciphertext if the Keystore key is missing or invalidated.
- Keep storage error handling visible in the manager and autofill paths.
- JVM regression tests cover missing-key behavior, AES-GCM round trips, truncated/invalid payloads, and authentication-tag tampering.
- Test create, read, replace, delete, app restart, and key invalidation behavior on Android devices before release.
- Any future migration or export format must be separately designed, authenticated, user-initiated, and covered by tests.
