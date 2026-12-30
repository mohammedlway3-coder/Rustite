const crypto = require("node:crypto");
const { initializeApp } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");
const { getFirestore, Timestamp, FieldValue } = require("firebase-admin/firestore");
const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const logger = require("firebase-functions/logger");

initializeApp();

const resendApiKey = defineSecret("RESEND_API_KEY");
const resetCodeSecret = defineSecret("RESET_CODE_SECRET");
const mailFrom = defineSecret("RESET_EMAIL_FROM");

const REGION = "us-central1";
const CODE_TTL_MS = 10 * 60 * 1000;
const SEND_COOLDOWN_MS = 60 * 1000;
const SEND_WINDOW_MS = 60 * 60 * 1000;
const MAX_SENDS_PER_WINDOW = 3;
const MAX_VERIFY_ATTEMPTS = 5;

async function delayGenericAccountResponse() {
  // Missing/unverified accounts and invalid verification attempts use a shared extra delay and generic public message.
  await new Promise((resolve) => setTimeout(resolve, 200));
}

function normalizeEmail(value) {
  return typeof value === "string" ? value.trim().toLowerCase() : "";
}

function emailDocumentId(email, secret) {
  return crypto.createHmac("sha256", secret).update("email:" + email).digest("hex");
}

function codeDigest(email, code, secret) {
  return crypto.createHmac("sha256", secret).update(email + ":" + code).digest("hex");
}

function safeEqualHex(left, right) {
  if (typeof left !== "string" || typeof right !== "string" ||
      !/^[a-f0-9]{64}$/i.test(left) || !/^[a-f0-9]{64}$/i.test(right)) {
    return false;
  }
  return crypto.timingSafeEqual(Buffer.from(left, "hex"), Buffer.from(right, "hex"));
}

async function sendResetEmail(email, code) {
  const response = await fetch("https://api.resend.com/emails", {
    method: "POST",
    headers: {
      Authorization: "Bearer " + resendApiKey.value(),
      "Content-Type": "application/json"
    },
    body: JSON.stringify({
      from: mailFrom.value(),
      to: [email],
      subject: "Your Rustite password reset code",
      text: "Your Rustite password reset code is " + code +
        ". It expires in 10 minutes and can only be used once. If you did not request this, you can ignore this email.",
      html: "<div style=\"font-family:Arial,sans-serif;max-width:480px;margin:auto;padding:24px\">" +
        "<h2>Reset your Rustite password</h2><p>Enter this temporary code in Rustite:</p>" +
        "<p style=\"font-size:32px;font-weight:700;letter-spacing:8px\">" + code + "</p>" +
        "<p>This code expires in 10 minutes and can only be used once.</p>" +
        "<p>If you did not request a password reset, you can ignore this email.</p></div>"
    })
  });
  if (!response.ok) {
    // Do not log provider response bodies: they may contain recipient or delivery metadata.
    logger.error("Password reset email delivery failed", { status: response.status });
    throw new Error("Email delivery failed");
  }
}

exports.requestPasswordResetCode = onCall(
  { region: REGION, enforceAppCheck: true, secrets: [resendApiKey, resetCodeSecret, mailFrom] },
  async (request) => {
    const email = normalizeEmail(request.data && request.data.email);
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) || email.length > 254) {
      throw new HttpsError("invalid-argument", "Enter a valid email address.");
    }

    const auth = getAuth();
    let user;
    try {
      user = await auth.getUserByEmail(email);
    } catch (error) {
      if (error.code === "auth/user-not-found") {
        await delayGenericAccountResponse();
        return { message: "If a Rustite account exists for that address, a code will be sent." };
      }
      logger.error("Could not look up account for password reset", { code: error.code });
      throw new HttpsError("internal", "Could not process the request. Try again later.");
    }

    // Only email/password accounts can reset a password this way.
    if (!user.emailVerified || !user.providerData.some((provider) => provider.providerId === "password")) {
      await delayGenericAccountResponse();
      return { message: "If a Rustite account exists for that address, a code will be sent." };
    }

    const now = Date.now();
    const db = getFirestore();
    const docId = emailDocumentId(email, resetCodeSecret.value());
    const ref = db.collection("passwordResetChallenges").doc(docId);
    const code = crypto.randomInt(0, 1000000).toString().padStart(6, "0");
    const digest = codeDigest(email, code, resetCodeSecret.value());

    const allowed = await db.runTransaction(async (tx) => {
      const snap = await tx.get(ref);
      const data = snap.exists ? snap.data() : {};
      const lastSentAt = Number(data.lastSentAtMs || 0);
      const windowStart = Number(data.windowStartMs || 0);
      const sendCount = now - windowStart < SEND_WINDOW_MS ? Number(data.sendCount || 0) : 0;

      if (now - lastSentAt < SEND_COOLDOWN_MS || sendCount >= MAX_SENDS_PER_WINDOW) {
        return false;
      }

      tx.set(ref, {
        codeHash: digest,
        expiresAt: Timestamp.fromMillis(now + CODE_TTL_MS),
        attempts: 0,
        consumed: false,
        createdAt: FieldValue.serverTimestamp(),
        lastSentAtMs: now,
        windowStartMs: sendCount === 0 ? now : windowStart,
        sendCount: sendCount + 1
      });
      return true;
    });

    if (allowed) {
      try {
        await sendResetEmail(email, code);
      } catch (error) {
        // Invalidate the one-time code but retain send cooldown and hourly counters.
        // Deleting the document here would let repeated delivery failures bypass limits.
        await db.runTransaction(async (tx) => {
          const snap = await tx.get(ref);
          if (!snap.exists) return;
          tx.update(ref, {
            codeHash: FieldValue.delete(),
            expiresAt: FieldValue.delete(),
            attempts: FieldValue.delete(),
            consumed: true,
            deliveryFailedAt: FieldValue.serverTimestamp()
          });
        }).catch((cleanupError) => {
          logger.error("Could not invalidate failed password reset challenge", {
            code: cleanupError.code || "unknown"
          });
        });
        // Keep the public response indistinguishable from the normal request path.
        logger.warn("Password reset request could not be delivered");
      }
    }

    return { message: "If a Rustite account exists for that address, a code will be sent." };
  }
);

exports.verifyPasswordResetCode = onCall(
  { region: REGION, enforceAppCheck: true, secrets: [resetCodeSecret] },
  async (request) => {
    const email = normalizeEmail(request.data && request.data.email);
    const code = typeof request.data?.code === "string" ? request.data.code.trim() : "";
    const newPassword = typeof request.data?.newPassword === "string" ? request.data.newPassword : "";

    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) ||
        !/^\d{6}$/.test(code) || newPassword.length < 8 || newPassword.length > 128) {
      throw new HttpsError("invalid-argument", "Enter the six-digit code and a password of at least 8 characters.");
    }

    const auth = getAuth();
    let user;
    try {
      user = await auth.getUserByEmail(email);
    } catch (_) {
      await delayGenericAccountResponse();
      throw new HttpsError("invalid-argument", "The code is invalid or expired. Request a new code.");
    }
    if (!user.emailVerified || !user.providerData.some((provider) => provider.providerId === "password")) {
      await delayGenericAccountResponse();
      throw new HttpsError("invalid-argument", "The code is invalid or expired. Request a new code.");
    }

    const db = getFirestore();
    const docId = emailDocumentId(email, resetCodeSecret.value());
    const ref = db.collection("passwordResetChallenges").doc(docId);
    const submittedDigest = codeDigest(email, code, resetCodeSecret.value());
    const result = await db.runTransaction(async (tx) => {
      const snap = await tx.get(ref);
      if (!snap.exists) return "invalid";
      const data = snap.data();
      const expiresAt = data.expiresAt && data.expiresAt.toMillis ? data.expiresAt.toMillis() : 0;
      if (data.consumed || expiresAt < Date.now() || Number(data.attempts || 0) >= MAX_VERIFY_ATTEMPTS) {
        return "invalid";
      }
      if (!safeEqualHex(data.codeHash, submittedDigest)) {
        tx.update(ref, { attempts: FieldValue.increment(1) });
        return "invalid";
      }
      tx.update(ref, { consumed: true, consumedAt: FieldValue.serverTimestamp() });
      return "valid";
    });

    if (result !== "valid") {
      // Keep invalid-code and missing-account responses on the same generic delay path.
      await delayGenericAccountResponse();
      throw new HttpsError("invalid-argument", "The code is invalid or expired. Request a new code.");
    }

    try {
      await auth.updateUser(user.uid, { password: newPassword });
      await auth.revokeRefreshTokens(user.uid);
      return { message: "Your Rustite password has been updated. Sign in with your new password." };
    } catch (error) {
      logger.error("Password reset update failed", { code: error.code });
      throw new HttpsError("internal", "Could not update the password. Request a new code and try again.");
    }
  }
);
