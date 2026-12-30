# Firebase App Check setup for Rustite

Rustite uses the Play Integrity App Check provider. The project distributes APKs directly, so register the Android app for off-Play distribution in Firebase App Check.

## Required setup before deploying the callable-function changes

1. Add the `RUSTITE_UPDATE_SIGNING_KEY_BASE64` GitHub Actions secret using the entire one-line value in `RUSTITE_UPDATE_SIGNING_KEY_BASE64.txt`. Do not commit that file or paste the key into source code.
2. Merge the security update and wait for the Android release workflow to publish a signed update manifest. The workflow summary also prints the release APK signing certificate SHA-256 fingerprint.
3. In Firebase Console, open **Security → App Check**, register the Android app with the Play Integrity provider, and use the release certificate SHA-256 fingerprint from the Actions summary.
4. Because Rustite is distributed outside Google Play, configure the Play Integrity advanced setting to allow unrecognized app versions. Do not require the Play-recognized or licensed verdicts for this distribution model. Use an appropriate device-integrity requirement.
5. Install the new Rustite APK on the device and confirm account/password-reset requests still work.
6. Only then deploy the updated `functions/` code. Both password-reset callable functions enforce App Check and will reject older clients that do not send valid App Check tokens.

Do not deploy the enforcement change before installing the App Check-enabled APK. Existing versions do not attach App Check tokens.

## Update manifest signing

The update workflow signs `latest.json` with a dedicated Ed25519 key. The app verifies the signature against a pinned public key before trusting any version, download URL, or checksum. Keep the private key only in the GitHub Actions secret. If the key must be rotated, ship an app update that trusts the replacement public key before switching the workflow signer.
