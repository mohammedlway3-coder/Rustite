# Rustite six-digit password reset setup

This backend sends a six-digit code to verified Rustite email/password accounts and changes the Firebase Authentication password after the code is verified.

## Security behavior

- Codes are generated only in Cloud Functions using a cryptographically secure random generator.
- Only an HMAC hash of the code is stored in Firestore; the plaintext code is sent by email and is never stored.
- Codes expire after 10 minutes and are single-use.
- Five incorrect attempts invalidate a code.
- Requests are limited to one per minute and three per hour per account.
- Responses do not reveal whether an email address has a Rustite account.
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

Enable Firebase App Check for the Android app and then set `enforceAppCheck: true` on both callable functions. Configure appropriate monitoring and billing alerts. The callable endpoints are not yet integrated into the Android UI; the next app change will add the Forgot password flow and call these functions.
