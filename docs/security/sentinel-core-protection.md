# Sentinel Core Protection

## Security objective

Sentinel's security-critical logic must not be modifiable by websites, browser scripts, Void cards, Marketplace modules, downloaded content, or ordinary app data. The Security Centre is native app code, not a web page or installable Marketplace module.

## Android enforcement boundary

- Sentinel code is compiled into the signed Rustite APK. It is not loaded from Firestore, remote configuration, a website, a Marketplace module, or a downloaded script.
- Sentinel's Activity is non-exported. External applications cannot launch it through an exported component.
- Browser JavaScript and module APIs must not expose a write interface to Sentinel code, its resources, or its security policy.
- Security policy and trust anchors must be read-only at runtime. Do not store the authoritative policy in SharedPreferences, Firestore, or another user-writable location.
- Only a Rustite APK update accepted by Android's package installer and signed by the trusted Rustite signing identity can replace the installed app code. The user/system installer flow remains in control.
- Sentinel should fail closed if integrity evidence is missing or inconsistent. It must not repair, overwrite, or disable its own checks based only on data supplied by the component being checked.

## What this does not mean

No application can make its source code impossible for its own maintainers to change. Rustite developers can change source code and publish a new release through the trusted signing/update process. A sufficiently privileged device compromise can also attack the operating system or app process.

The goal is therefore to make unauthorized runtime modification and untrusted component modification unavailable, and to make legitimate code changes attributable to a reviewed source change and a trusted signed release.

## Repository-side controls to enable

Configure GitHub repository rules for `main`:

1. Require pull requests before merging.
2. Require the Rustite security baseline and Android validation checks.
3. Require CODEOWNER review for security-critical paths.
4. Block force pushes and branch deletion.
5. Restrict who can bypass the ruleset.
6. Protect release workflows and signing configuration; never place signing keys in source control.
7. Prefer signed commits and signed release attestations where practical.

These are repository settings and cannot be enforced merely by adding a file to the source tree.

## Future implementation requirements

- Pin the expected Rustite signing-certificate digest in a reviewed trust configuration and verify installed package signer metadata.
- Keep Sentinel's critical policy in native code, with no dynamic class loading or remote policy override.
- Add regression tests proving that untrusted modules and web content cannot invoke or mutate Sentinel internals.
- Record security-policy version and verification results without collecting passwords, TOTP seeds, QR payloads, browsing history, or other secrets.
- Treat any self-integrity mismatch as a high-priority alert. Do not trust a compromised in-app screen as the sole recovery authority.
