package dev.rustite

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64

/** Device-local encrypted storage for website credentials. Plaintext passwords never enter preferences. */
class SavedCredentialVault(context: Context) {
    data class Entry(val id: String, val host: String, val username: String)
    private val prefs = context.getSharedPreferences("rustite_encrypted_vault", Context.MODE_PRIVATE)
    private val alias = "rustite.website.credentials.v1"
    private val store = "AndroidKeyStore"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(store).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, store)
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String): JSONObject {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return JSONObject().put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
    }

    private fun decrypt(record: JSONObject): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(record.getString("iv"), Base64.NO_WRAP)))
        return cipher.doFinal(Base64.decode(record.getString("data"), Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }

    @Synchronized fun list(): List<Entry> {
        val array = JSONArray(prefs.getString("records", "[]"))
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            Entry(item.optString("id"), item.optString("host"), item.optString("username"))
        }.filter { it.id.isNotBlank() && it.host.isNotBlank() }
    }

    @Synchronized fun save(host: String, username: String, password: String) {
        val normalized = host.trim().lowercase().removePrefix("www.")
        require(normalized.isNotBlank() && username.isNotBlank() && password.isNotEmpty())
        val old = JSONArray(prefs.getString("records", "[]"))
        val records = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("host") == normalized && item.optString("username") == username) continue
            records.put(item)
        }
        records.put(JSONObject().put("id", UUID.randomUUID().toString()).put("host", normalized)
            .put("username", username).put("secret", encrypt(JSONObject().put("username", username).put("password", password).toString())))
        check(prefs.edit().putString("records", records.toString()).commit()) { "Vault write failed" }
    }

    @Synchronized fun credentialFor(host: String): Pair<String, String>? {
        val normalized = host.lowercase().removePrefix("www.")
        val records = JSONArray(prefs.getString("records", "[]"))
        for (i in 0 until records.length()) {
            val item = records.optJSONObject(i) ?: continue
            if (item.optString("host") != normalized) continue
            val secret = JSONObject(decrypt(item.getJSONObject("secret")))
            return secret.getString("username") to secret.getString("password")
        }
        return null
    }

    @Synchronized fun delete(id: String) {
        val old = JSONArray(prefs.getString("records", "[]"))
        val records = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("id") != id) records.put(item)
        }
        check(prefs.edit().putString("records", records.toString()).commit()) { "Vault write failed" }
    }
}