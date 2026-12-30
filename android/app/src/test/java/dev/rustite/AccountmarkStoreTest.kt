package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import javax.crypto.spec.SecretKeySpec

class AccountmarkStoreTest {
    private val key = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")

    @Test
    fun existingKeyIsReusedEvenWhenEncryptedDataExists() {
        assertSame(key, accountmarkExistingKeyOrFail(key, hasEncryptedData = true))
    }

    @Test
    fun missingKeyIsAllowedOnlyForAnEmptyStore() {
        assertNull(accountmarkExistingKeyOrFail(null, hasEncryptedData = false))
    }

    @Test
    fun missingKeyWithSavedCiphertextFailsClosed() {
        val error = try {
            accountmarkExistingKeyOrFail(null, hasEncryptedData = true)
            throw AssertionError("Expected Accountmark to refuse key replacement")
        } catch (expected: AccountmarkStore.StoreException) {
            expected
        }

        assertEquals(
            "The Accountmark encryption key is unavailable. Saved records have been preserved; do not clear app data.",
            error.message
        )
    }
}
