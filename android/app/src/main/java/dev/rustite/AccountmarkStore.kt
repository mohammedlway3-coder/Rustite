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
 */
internal class AccountmarkStore(context: Context) {
    private val prefs = context.getSharedPreferences("rustite_accountmark", Context.MODE_PRIVATE)
    private val alias = "rustite.accountmark.aes"

    data class Entry(val site: String, val username: String, val password: String)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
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
        val encrypted = cipher.doFinal(plain)
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val all = Base64.decode(encoded, Base64.NO_WRAP)
        require(all.size > 12) { "Encrypted Accountmark data is invalid" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all.copyOfRange(0, 12)))
        return cipher.doFinal(all.copyOfRange(12, all.size))
    }

    fun entries(): List<Entry> {
        val encoded = prefs.getString("encrypted_entries", null) ?: return emptyList()
        return try {
            val array = JSONArray(String(decrypt(encoded), Charsets.UTF_8))
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                Entry(item.optString("site"), item.optString("username"), item.optString("password"))
            }
        } catch (_: Exception) { emptyList() }
    }

    fun save(entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().put("site", entry.site).put("username", entry.username).put("password", entry.password))
        }
        prefs.edit().putString("encrypted_entries", encrypt(array.toString().toByteArray(Charsets.UTF_8))).apply()
    }
}
