# Rustite Void workspace format

The `.void` extension is Rustite's portable, encrypted Void-board format.

## Container version 1

A file contains the following binary framing:

| Field | Size |
| --- | ---: |
| Magic `RVOID001` | 8 bytes |
| PBKDF2 salt | 16 bytes |
| AES-GCM nonce | 12 bytes |
| Authenticated ciphertext | Remaining bytes |

The ciphertext is a ZIP archive containing:

- `manifest.json`: versioned workspace JSON, card coordinates and dimensions, website URLs, note/image references, card connections, and camera position/zoom. Note text is stored as its own encrypted asset.
- `assets/<64-lowercase-hex-id>.bin`: note text, pinned images, and note-image data referenced by the manifest. Every note and image asset receives a 64-character lowercase hexadecimal identifier.

## Security

- The ZIP and manifest are encrypted together with AES-256-GCM.
- The encryption key is derived from the user's export password with PBKDF2-HMAC-SHA256 (210,000 iterations) and a per-file random salt.
- The magic value is supplied as AES-GCM additional authenticated data. The salt derives the key and the nonce is used for GCM; changing any of these header fields causes authentication to fail. Incorrect passwords and modified files fail before the archive is parsed.
- The password is never stored in the file. Rustite cannot recover a lost export password.
- Imports enforce a 256 MiB expanded-size limit and accept only one manifest plus correctly named asset entries. Duplicate manifests, duplicate asset identifiers, unsupported ZIP paths, and invalid asset references are rejected.
- The importer validates the format version, card types, website schemes, and referenced asset identifiers before replacing the visible board.

## Portability and scope

Website URLs are restored, but website cookies, signed-in sessions, browser history, and downloaded files are not exported. Image and note-image bytes are embedded so they do not depend on another app's temporary content URI permissions. A workspace import replaces the current Void board only after the user confirms. Export streams ZIP entries through AES-GCM into an app-private temporary file and copies the completed encrypted archive to the destination only after ZIP and GCM finalization succeed. This prevents a failed export from leaving a partially valid-looking .void file at the destination.

## Compatibility

Version 1 readers must reject unknown format versions rather than guessing. Future format changes should increment `version` and preserve an explicit migration path.
