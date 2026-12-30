package dev.rustite

import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Pure AES-GCM payload codec, separated so corruption behavior can be regression-tested. */
internal object AccountmarkCipher {
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

    fun encrypt(plain: ByteArray, key: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        if (iv.size != GCM_IV_BYTES) {
            throw AccountmarkStore.StoreException("Android Keystore returned an unsupported Accountmark IV.")
        }
        val encrypted = cipher.doFinal(plain)
        return Base64.getEncoder().encodeToString(iv + encrypted)
    }

    fun decrypt(encoded: String, key: SecretKey): ByteArray {
        val all = try {
            Base64.getDecoder().decode(encoded)
        } catch (error: IllegalArgumentException) {
            throw AccountmarkStore.StoreException("Saved Accountmark data has an invalid encoding.", error)
        }
        if (all.size < GCM_IV_BYTES + GCM_TAG_BYTES) {
            throw AccountmarkStore.StoreException("Saved Accountmark data is incomplete.")
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(GCM_TAG_BITS, all.copyOfRange(0, GCM_IV_BYTES))
        )
        return try {
            cipher.doFinal(all.copyOfRange(GCM_IV_BYTES, all.size))
        } catch (error: AEADBadTagException) {
            throw AccountmarkStore.StoreException(
                "Saved Accountmark data failed its integrity check. The encrypted records were left untouched.",
                error
            )
        }
    }
}
