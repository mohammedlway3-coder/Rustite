# Security Policy

## Supported versions

Security fixes are developed against the latest published Rustite release and the current `main` branch. Older releases may not receive backported fixes. Please update to the latest release before reporting an issue where practical.

## Reporting a vulnerability

Please do not publish exploit details, proof-of-concept code, credentials, personal data, or an unpatched vulnerability in a public issue or discussion.

Use GitHub's **Private vulnerability reporting** for this repository when it is enabled:
https://github.com/mohammedlway3-coder/Rustite/security/advisories/new

If private reporting is unavailable, open a public issue containing only a brief, non-sensitive request for a private contact channel. Do not include exploit steps or sensitive material in that issue.

Please include, when safe:
- Rustite version and Android version/device class.
- Affected component (GeckoView, Void WebView, updater, Marketplace, account, or local storage).
- Impact and a concise description of the security boundary involved.
- Minimal reproduction information that does not expose real user data.

## Response and disclosure

Rustite is maintained by a solo developer, so response times may vary. Reports will be reviewed as soon as practical. Please allow time for triage, a fix, and a release before public disclosure. Coordinated disclosure is appreciated.

## Scope

Examples of in-scope issues include:
- Remote websites crossing into Rustite's native app privileges or data.
- WebView/GeckoView permission, origin, navigation, or JavaScript bridge boundary failures.
- Update integrity, APK signing, or Delta patch verification failures.
- Marketplace signature or module-isolation bypasses.
- Exposure of authenticator, account, or encrypted Void workspace secrets.
- Security-sensitive data leakage or privilege escalation caused by Rustite.

Please avoid reporting ordinary website vulnerabilities that do not involve Rustite, unsupported-device issues without a security impact, or findings that rely solely on a compromised Android operating system.

## Dependency and GeckoView maintenance

Automated dependency update checks are configured weekly for Android/Gradle, Rust/Cargo, and GitHub Actions dependencies. GeckoView is bundled into Rustite, so a GeckoView update requires an app release rather than a server-side change.

The maintainer should review Mozilla's Firefox and GeckoView security advisories at least weekly, triage any critical or high-severity issue affecting the bundled GeckoView version, and prioritize a tested Rustite release. Dependency update pull requests should be reviewed for compatibility and security impact before merging; automated updates are not automatically trusted.
