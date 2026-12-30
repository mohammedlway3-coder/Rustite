package dev.rustite

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Accountmark is an explicit, local-only credential notebook.
 * Records are encrypted with an Android Keystore AES-GCM key; nothing is cloud-synced.
 *
 * Reads fail closed: missing keys or damaged ciphertext must never look like an empty
 * vault, because a subsequent save could otherwise overwrite the user's only copy.
 */
internal class AccountmarkStore(context: Context) {
    private val prefs = context.getSharedPreferences("rustite_accountmark", Context.MODE_PRIVATE)
    private val alias = "rustite.accountmark.aes"

    data class Entry(val site: String, val username: String, val password: String)

    class StoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        val usable = accountmarkExistingKeyOrFail(existing, prefs.contains("encrypted_entries"))
        if (usable != null) return usable

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        if (iv.size != GCM_IV_BYTES) throw StoreException("Android Keystore returned an unsupported Accountmark IV.")
        val encrypted = cipher.doFinal(plain)
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val all = Base64.decode(encoded, Base64.NO_WRAP)
        if (all.size <= GCM_IV_BYTES) throw StoreException("Saved Accountmark data is incomplete.")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, all.copyOfRange(0, GCM_IV_BYTES)))
        return cipher.doFinal(all.copyOfRange(GCM_IV_BYTES, all.size))
    }

    fun entries(): List<Entry> {
        val encoded = prefs.getString("encrypted_entries", null) ?: return emptyList()
        try {
            val plain = decrypt(encoded)
            try {
                val array = JSONArray(String(plain, Charsets.UTF_8))
                return (0 until array.length()).map { index ->
                    val item = array.optJSONObject(index)
                        ?: throw StoreException("Saved Accountmark data contains an invalid entry.")
                    val site = item.optString("site")
                    val username = item.optString("username")
                    val password = item.optString("password")
                    if (site.isBlank() || username.isBlank() || password.isBlank()) {
                        throw StoreException("Saved Accountmark data contains an incomplete entry.")
                    }
                    Entry(site, username, password)
                }
            } finally {
                plain.fill(0)
            }
        } catch (error: StoreException) {
            throw error
        } catch (error: Exception) {
            throw StoreException(
                "Accountmark could not decrypt its saved data. The encrypted records were left untouched.",
                error
            )
        }
    }

    fun save(entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            require(entry.site.isNotBlank() && entry.username.isNotBlank() && entry.password.isNotBlank()) {
                "Accountmark entries must contain a site, username, and password."
            }
            array.put(JSONObject().put("site", entry.site).put("username", entry.username).put("password", entry.password))
        }
        val plain = array.toString().toByteArray(Charsets.UTF_8)
        val encoded = try {
            encrypt(plain)
        } catch (error: StoreException) {
            throw error
        } catch (error: Exception) {
            throw StoreException("Accountmark could not access its encryption key. Existing records were preserved.", error)
        } finally {
            plain.fill(0)
        }
        if (!prefs.edit().putString("encrypted_entries", encoded).commit()) {
            throw StoreException("Accountmark could not save changes to device storage.")
        }
    }

    private companion object {
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}

/** Returns an existing key, or refuses to create a replacement over encrypted records. */
internal fun accountmarkExistingKeyOrFail(existing: SecretKey?, hasEncryptedData: Boolean): SecretKey? {
    if (existing != null) return existing
    if (hasEncryptedData) {
        throw AccountmarkStore.StoreException(
            "The Accountmark encryption key is unavailable. Saved records have been preserved; do not clear app data."
        )
    }
    return null
}
