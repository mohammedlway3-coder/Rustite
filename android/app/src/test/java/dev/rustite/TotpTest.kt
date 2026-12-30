package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TotpTest {
    @Test
    fun matchesRfc6238Sha1Vector() {
        val secret = "12345678901234567890".toByteArray(Charsets.US_ASCII)

        assertEquals("94287082", Totp.generate(secret, 59, digits = 8, algorithm = "SHA1"))
        assertEquals("287082", Totp.generate(secret, 59, digits = 6, algorithm = "SHA1"))
    }

    @Test
    fun matchesRfc6238Sha256Vector() {
        val secret = "12345678901234567890123456789012".toByteArray(Charsets.US_ASCII)

        assertEquals("46119246", Totp.generate(secret, 59, digits = 8, algorithm = "SHA256"))
    }

    @Test
    fun matchesRfc6238Sha512Vector() {
        val secret = "1234567890123456789012345678901234567890123456789012345678901234"
            .toByteArray(Charsets.US_ASCII)

        assertEquals("90693936", Totp.generate(secret, 59, digits = 8, algorithm = "SHA512"))
    }

    @Test
    fun rejectsInvalidTimeAndParameters() {
        val secret = "12345678901234567890".toByteArray(Charsets.US_ASCII)
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, -1) }
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, 0, digits = 7) }
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, 0, periodSeconds = 0) }
    }
}
