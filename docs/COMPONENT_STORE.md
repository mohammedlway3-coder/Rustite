# Rustite Component Store

The first Store release is a verified catalog for independently packaged Android companion apps. It is not a dynamic code/plugin loader.

## COMMS-O1 listing

- Component ID: `dev.rustite.comms-o1`
- Android package: `org.comms.o1`
- Artifact type: independently signed Android APK
- Catalog host: the COMMS-O1 repository's `catalog/catalog.json`
- Publisher key ID: `rustite-component-2026-01`

## Trust and installation

Rustite pins the Ed25519 public key in `ComponentStoreActivity`. The Store verifies the catalog signature, the manifest checksum, and the manifest signature before displaying install actions. The APK is downloaded over HTTPS and checked against the signed byte size and SHA-256. Rustite then inspects its package name, version code, and signing-certificate SHA-256 before passing it to Android's package installer.

Android remains responsible for the final install/update confirmation. Rustite rechecks the installed package version and signing identity after returning to the Store. A mismatched signer blocks updates.

The metadata publisher uses compact, sorted-key UTF-8 JSON for signing. The component schema currently contains only integer numeric values, avoiding floating-point canonicalization differences.

## Release signing

The COMMS-O1 repository release workflow requires protected GitHub Actions secrets:

- `COMMS_RELEASE_KEYSTORE_BASE64`
- `COMMS_RELEASE_STORE_PASSWORD`
- `COMMS_RELEASE_KEY_ALIAS`
- `COMMS_RELEASE_KEY_PASSWORD`
- `RUSTITE_COMPONENT_SIGNING_KEY`

The APK keystore and Ed25519 metadata key are separate. Neither private key belongs in source control. The corresponding Ed25519 public key is pinned in the Rustite app.

## Current scope

The first listing identifies COMMS-O1 as experimental. Marketplace availability does not certify that peer connectivity works on every network or that the prototype is suitable for sensitive communications. Account handoff, synchronized conversations, push notifications, voice messages, and production end-to-end encryption are not included in this Store release.
