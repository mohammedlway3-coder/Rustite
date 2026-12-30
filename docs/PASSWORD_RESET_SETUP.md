# Rustite six-digit password reset setup

This backend sends a six-digit code to verified Rustite email/password accounts and changes the Firebase Authentication password after the code is verified.

## Security behavior

- Codes are generated only in Cloud Functions using a cryptographically secure random generator.
- Only an HMAC hash of the code is stored in Firestore; the plaintext code is sent by email and is never stored.
- Codes expire after 10 minutes and are single-use.
- Five incorrect attempts invalidate a code.
- Requests are limited to one per minute and three per hour per account. Failed email delivery invalidates the one-time code but preserves those counters, so provider failures cannot reset the limit.
- The public response message is generic for missing, unverified, ineligible, rate-limited, and eligible accounts. A short delay is applied to missing/unverified accounts and invalid verification attempts; network and email-provider latency can still vary, so this is not a perfect timing-side-channel defense. App Check and per-email rate limits are additional controls.
- Password reset is limited to verified email/password accounts.
- Successful resets revoke existing Firebase refresh tokens.
- The reset collection is not accessible to app clients; Admin SDK functions access it server-side.

## Email provider

The implementation uses Resend's HTTPS email API. Before deployment, an account owner must:

1. Set up a Resend account and verify a sender domain they control.
2. Choose a sender address on that verified domain, for example `Rustite <accounts@example.com>`.
3. Ensure the Firebase project is on the Blaze plan, which is required for deploying Cloud Functions.
4. Install the Firebase CLI and authenticate with the Firebase project owner account.
5. From the repository root, run:

```sh
cd functions
npm install
cd ..
firebase functions:secrets:set RESEND_API_KEY
firebase functions:secrets:set RESET_CODE_SECRET
firebase functions:secrets:set RESET_EMAIL_FROM
firebase deploy --only functions
```

For `RESET_CODE_SECRET`, use a long random secret (at least 32 random bytes). For `RESET_EMAIL_FROM`, enter the verified sender, such as `Rustite <accounts@example.com>`. Never commit these values or paste them into chat or source files.

## Before production

The Android application installs the Play Integrity App Check provider, and both callable functions already set `enforceAppCheck: true`. In Firebase Console, register the Android app with App Check, configure Play Integrity, and confirm the release signing certificate is registered. Test the release build against the deployed functions before launch. Configure monitoring and billing alerts.

The Android Forgot password flow is already integrated in MainActivity. It calls `requestPasswordResetCode`, then `verifyPasswordResetCode`, and signs out after a successful password change. The flow intentionally shows a generic response and does not disclose whether an address has an account.
