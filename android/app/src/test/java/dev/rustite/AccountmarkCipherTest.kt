package dev.rustite

import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AccountmarkCipherTest {
    private val key = SecretKeySpec(ByteArray(16) { (it * 7).toByte() }, "AES")

    @Test
    fun encryptDecryptRoundTripPreservesPlaintext() {
        val plaintext = """[{"site":"example.com","username":"user","password":"secret"}]"""
            .toByteArray(Charsets.UTF_8)

        val encoded = AccountmarkCipher.encrypt(plaintext, key)
        val decrypted = AccountmarkCipher.decrypt(encoded, key)

        assertArrayEquals(plaintext, decrypted)
        plaintext.fill(0)
        decrypted.fill(0)
    }

    @Test
    fun eachEncryptionUsesFreshRandomIv() {
        val plaintext = "same payload".toByteArray(Charsets.UTF_8)

        val first = AccountmarkCipher.encrypt(plaintext, key)
        val second = AccountmarkCipher.encrypt(plaintext, key)

        assertNotEquals(first, second)
        plaintext.fill(0)
    }

    @Test
    fun tamperedAuthenticationTagIsRejected() {
        val encoded = AccountmarkCipher.encrypt("vault".toByteArray(Charsets.UTF_8), key)
        val bytes = Base64.getDecoder().decode(encoded)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        val tampered = Base64.getEncoder().encodeToString(bytes)

        assertThrows(AccountmarkStore.StoreException::class.java) {
            AccountmarkCipher.decrypt(tampered, key)
        }
        bytes.fill(0)
    }

    @Test
    fun truncatedAndInvalidBase64PayloadsAreRejected() {
        val truncated = Base64.getEncoder().encodeToString(ByteArray(12))
        assertThrows(AccountmarkStore.StoreException::class.java) {
            AccountmarkCipher.decrypt(truncated, key)
        }
        assertThrows(AccountmarkStore.StoreException::class.java) {
            AccountmarkCipher.decrypt("not-base64***", key)
        }
    }
}
