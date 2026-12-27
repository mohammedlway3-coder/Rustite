# Rustite Marketplace

The Marketplace is a general-purpose component catalog. It is not tied to any one companion app or publisher.

## Current implementation

- Signed catalog retrieval from `marketplace/catalog.json`.
- Ed25519 verification using the public key pinned in `ComponentStoreActivity.kt`.
- Per-component manifest hash and signature verification.
- Rustite/Android compatibility checks.
- Generic Android companion-app APK download, size/hash verification, package/version/certificate inspection, and Android installer hand-off.
- Installed-app detection and launch/update actions.
- Web-component metadata can be listed, but its restricted runtime is not enabled yet.

The initial catalog is intentionally empty. No unrelated app has been inserted as filler. Add a component only after its publisher, manifest, release artifact, compatibility, and signing identity are ready.

## Catalog format

Each catalog entry contains:
- `id`: stable component ID.
- `manifestUrl`: HTTPS URL of the component's signed manifest.
- `manifestSha256`: SHA-256 of the exact manifest bytes.

The catalog itself is signed. Its schema is in [catalog.schema.json](../marketplace/catalog.schema.json). Component manifests follow [manifest.schema.json](components/manifest.schema.json).

## Publishing a component

1. Build and sign the Android APK with the publisher's release keystore.
2. Publish the APK at a stable HTTPS URL.
3. Calculate the APK SHA-256 and exact byte size.
4. Create a manifest conforming to the component schema. For Android apps, include the Android package name, version code, and SHA-256 fingerprint of the APK signing certificate.
5. Sign the manifest with the Rustite Marketplace Ed25519 signing key.
6. Publish the signed manifest over HTTPS and calculate its exact SHA-256.
7. Add its ID, manifest URL, and manifest SHA-256 to the catalog.
8. Sign the catalog and publish the updated `marketplace/catalog.json`.

Use the included signing helper:

```sh
python -m pip install cryptography
python marketplace/sign_json.py --input component.manifest.json --output component.manifest.signed.json --private-key /secure/path/rustite-marketplace-signing-key.pem
python marketplace/sign_json.py --input marketplace/catalog.unsigned.json --output marketplace/catalog.json --private-key /secure/path/rustite-marketplace-signing-key.pem
```

The helper reads an Ed25519 PEM private key and signs canonical JSON with the signature field omitted. It writes the signed JSON with a `signature` object containing the algorithm, key ID, and Base64 signature.

## Signing-key handling

The private key is a marketplace root of trust. Keep it offline or in a protected secrets manager. Never commit it, paste it into source files, or put it in a public issue. The public key is not secret and is pinned in the Rustite APK.

The current key ID is `rustite-marketplace-2026-12`. Replacing the public key requires a reviewed Rustite code change and app release. Do not rotate it merely by editing the remote catalog.

## Current limitations

- The initial catalog contains zero published components.
- The current app installs Android companion apps only.
- Web components are verified and displayed as listings, but cannot yet be launched in a restricted runtime.
- Component delta updates are described in the manifest contract but the Marketplace currently uses full APK downloads.
- Firebase identity hand-off is deliberately not part of the Marketplace contract.
