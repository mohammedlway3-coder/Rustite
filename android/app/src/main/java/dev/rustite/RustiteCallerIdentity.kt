package dev.rustite

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest
import java.util.Locale

/**
 * Verifies the Android identity of a bound Local API caller.
 *
 * The expected package name and certificate digest must come from Rustite's
 * verified Marketplace manifest, never from fields supplied by the caller.
 * Call this with Binder.getCallingUid() from inside the Binder transaction.
 */
internal object RustiteCallerIdentity {
    fun verify(
        context: Context,
        callingUid: Int,
        expectedPackageName: String,
        expectedCertificateSha256: String
    ): Boolean {
        if (callingUid <= 0 || expectedPackageName.isBlank()) return false
        val expectedDigest = normalizeDigest(expectedCertificateSha256) ?: return false
        val pm = context.packageManager
        val uidPackages = pm.getPackagesForUid(callingUid)?.toSet().orEmpty()
        if (!uidPackages.contains(expectedPackageName)) return false

        return try {
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                val info = pm.getPackageInfo(
                    expectedPackageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
                info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(expectedPackageName, PackageManager.GET_SIGNATURES)
                    .signatures?.map { it.toByteArray() }.orEmpty()
            }
            // Rustite Marketplace components are expected to have one signer.
            // Reject multi-signer packages rather than guessing which identity to trust.
            if (signatures.size != 1) return false
            val actual = MessageDigest.getInstance("SHA-256").digest(signatures.single())
            MessageDigest.isEqual(actual, hexToBytes(expectedDigest))
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    internal fun callerPackageMatches(uidPackages: Set<String>, expectedPackageName: String): Boolean =
        expectedPackageName.isNotBlank() && uidPackages.contains(expectedPackageName)

    internal fun certificateDigestMatches(certificateBytes: ByteArray, expectedSha256: String): Boolean {
        val normalized = normalizeDigest(expectedSha256) ?: return false
        val actual = MessageDigest.getInstance("SHA-256").digest(certificateBytes)
        return MessageDigest.isEqual(actual, hexToBytes(normalized))
    }

    private fun normalizeDigest(value: String): String? {
        val normalized = value.replace(":", "").lowercase(Locale.ROOT)
        return normalized.takeIf { it.length == 64 && it.all { char -> char in '0'..'9' || char in 'a'..'f' } }
    }

    private fun hexToBytes(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
}
