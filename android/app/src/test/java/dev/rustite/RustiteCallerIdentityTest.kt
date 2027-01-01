package dev.rustite

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class RustiteCallerIdentityTest {
    @Test fun packageMustBelongToBinderUid() {
        assertTrue(RustiteCallerIdentity.callerPackageMatches(setOf("dev.rustite.companion.qr"), "dev.rustite.companion.qr"))
        assertFalse(RustiteCallerIdentity.callerPackageMatches(setOf("dev.attacker.app"), "dev.rustite.companion.qr"))
        assertFalse(RustiteCallerIdentity.callerPackageMatches(emptySet(), "dev.rustite.companion.qr"))
    }

    @Test fun certificateMustMatchExpectedSha256() {
        val certificate = "Rustite test certificate".toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertTrue(RustiteCallerIdentity.certificateDigestMatches(certificate, digest))
        assertTrue(RustiteCallerIdentity.certificateDigestMatches(certificate, digest.uppercase()))
        assertTrue(RustiteCallerIdentity.certificateDigestMatches(certificate, digest.chunked(2).joinToString(":")))
        assertFalse(RustiteCallerIdentity.certificateDigestMatches(certificate, "0".repeat(64)))
        assertFalse(RustiteCallerIdentity.certificateDigestMatches(certificate, "not-a-digest"))
    }
}
