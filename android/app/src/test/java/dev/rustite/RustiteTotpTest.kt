package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class RustiteTotpTest {
    private fun ascii(value: String) = value.toByteArray(Charsets.US_ASCII)

    @Test
    fun rfc6238Sha1EightDigitVectors() {
        val secret = ascii("12345678901234567890")
        val vectors = listOf(
            59L to "94287082",
            1_111_111_109L to "07081804",
            1_111_111_111L to "14050471",
            1_234_567_890L to "89005924",
            2_000_000_000L to "69279037",
            20_000_000_000L to "65353130"
        )
        vectors.forEach { (time, expected) ->
            assertEquals("TOTP at $time", expected,
                Totp.generate(secret, time, digits = 8, algorithm = "SHA1"))
        }
    }

    @Test
    fun rfc6238Sha256AndSha512Vectors() {
        val sha256 = ascii("12345678901234567890123456789012")
        val sha512 = ascii("1234567890123456789012345678901234567890123456789012345678901234")
        assertEquals("46119246", Totp.generate(sha256, 59, 8, algorithm = "SHA256"))
        assertEquals("90693936", Totp.generate(sha512, 59, 8, algorithm = "SHA512"))
    }

    @Test
    fun sixDigitCodesAreZeroPaddedAndTimeBounded() {
        val secret = ascii("12345678901234567890")
        assertEquals("287082", Totp.generate(secret, 59))
        assertEquals(6, Totp.generate(secret, 59).length)
        assertEquals(Totp.generate(secret, 30), Totp.generate(secret, 59))
        assertEquals(Totp.generate(secret, 60), Totp.generate(secret, 89))
    }

    @Test
    fun rejectsInvalidParameters() {
        val secret = ascii("12345678901234567890")
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, -1) }
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, 1, digits = 7) }
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, 1, periodSeconds = 0) }
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(secret, 1, algorithm = "MD5") }
        assertThrows(IllegalArgumentException::class.java) { Totp.generate(byteArrayOf(), 1) }
    }

    @Test
    fun aesGcmDetectsModifiedCiphertext() {
        val generator = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = generator.generateKey()
        val encrypt = Cipher.getInstance("AES/GCM/NoPadding")
        encrypt.init(Cipher.ENCRYPT_MODE, key)
        val plaintext = "vault test payload".toByteArray(Charsets.UTF_8)
        val ciphertext = encrypt.doFinal(plaintext)
        val modified = ciphertext.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val decrypt = Cipher.getInstance("AES/GCM/NoPadding")
        decrypt.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypt.iv))
        assertThrows(Exception::class.java) { decrypt.doFinal(modified) }
    }
}
