package dev.rustite

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local-only TOTP vault foundation.
 *
 * Secrets are encrypted as one authenticated AES-256-GCM payload using a key
 * held by Android Keystore. No secret or generated code is sent to Firebase.
 * Callers must keep UI lifecycle and screen-capture policy outside this class.
 */
internal class RustiteAuthenticatorVault(
    private val preferences: android.content.SharedPreferences
) {
    data class Entry(
        val id: String,
        val issuer: String,
        val account: String,
        val secretBase32: String,
        val digits: Int = 6,
        val periodSeconds: Int = 30,
        val algorithm: String = "SHA1"
    )

    companion object {
        private const val KEY_ALIAS = "rustite.authenticator.vault.v1"
        private const val PREF_CIPHERTEXT = "vault_ciphertext_v1"
        private const val PREF_IV = "vault_iv_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val MAX_ENTRIES = 200
    }

    @Synchronized
    fun list(): List<Entry> = readEntries()

    @Synchronized
    fun add(issuer: String, account: String, secretBase32: String): Entry {
        val normalized = secretBase32.replace(" ", "").replace("-", "").uppercase()
        val secret = decodeBase32(normalized)
        require(secret.size >= 10) { "Authenticator secret is too short" }
        val entries = readEntries().toMutableList()
        require(entries.size < MAX_ENTRIES) { "Authenticator vault is full" }
        val entry = Entry(
            id = randomId(),
            issuer = issuer.trim().take(80),
            account = account.trim().take(160),
            secretBase32 = encodeBase32(secret)
        )
        require(entry.issuer.isNotBlank() && entry.account.isNotBlank()) {
            "Issuer and account are required"
        }
        entries.add(entry)
        writeEntries(entries)
        return entry
    }

    @Synchronized
    fun remove(id: String): Boolean {
        val entries = readEntries().toMutableList()
        val changed = entries.removeAll { it.id == id }
        if (changed) writeEntries(entries)
        return changed
    }

    @Synchronized
    fun code(id: String, epochSeconds: Long = System.currentTimeMillis() / 1000L): Code {
        val entry = readEntries().firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Authenticator entry not found")
        val period = entry.periodSeconds
        val counter = epochSeconds / period
        val secret = decodeBase32(entry.secretBase32)
        val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(secret, "HmacSHA1"))
        val hash = mac.doFinal(counterBytes)
        val offset = hash[hash.lastIndex].toInt() and 0x0f
        val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
            ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or
            (hash[offset + 3].toInt() and 0xff)
        val modulus = when (entry.digits) {
            6 -> 1_000_000
            8 -> 100_000_000
            else -> throw IllegalStateException("Unsupported TOTP digit count")
        }
        val value = (binary % modulus).toString().padStart(entry.digits, '0')
        return Code(value, (period - (epochSeconds % period)).toInt())
    }

    data class Code(val value: String, val secondsRemaining: Int)

    private fun readEntries(): List<Entry> {
        val encoded = preferences.getString(PREF_CIPHERTEXT, null) ?: return emptyList()
        val ivEncoded = preferences.getString(PREF_IV, null)
            ?: throw SecurityException("Authenticator vault metadata is incomplete")
        return try {
            val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
            val ciphertext = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            val json = String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            val array = JSONArray(json)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(Entry(
                        id = item.getString("id"),
                        issuer = item.getString("issuer"),
                        account = item.getString("account"),
                        secretBase32 = item.getString("secret"),
                        digits = item.optInt("digits", 6),
                        periodSeconds = item.optInt("period", 30),
                        algorithm = item.optString("algorithm", "SHA1")
                    ))
                }
            }
        } catch (error: Exception) {
            throw SecurityException("Authenticator vault could not be authenticated or decrypted", error)
        }
    }

    private fun writeEntries(entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject()
                .put("id", entry.id)
                .put("issuer", entry.issuer)
                .put("account", entry.account)
                .put("secret", entry.secretBase32)
                .put("digits", entry.digits)
                .put("period", entry.periodSeconds)
                .put("algorithm", entry.algorithm))
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(array.toString().toByteArray(Charsets.UTF_8))
        val editor = preferences.edit()
            .putString(PREF_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(PREF_CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
        check(editor.commit()) { "Could not persist authenticator vault" }
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private fun randomId(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun decodeBase32(value: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val clean = value.trimEnd('=')
        require(clean.isNotEmpty() && clean.all { it in alphabet }) { "Invalid Base32 secret" }
        val output = ArrayList<Byte>()
        var buffer = 0
        var bits = 0
        clean.forEach { char ->
            buffer = (buffer shl 5) or alphabet.indexOf(char)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                output.add(((buffer shr bits) and 0xff).toByte())
            }
        }
        return output.toByteArray()
    }

    private fun encodeBase32(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val output = StringBuilder()
        var buffer = 0
        var bits = 0
        bytes.forEach { byte ->
            buffer = (buffer shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                output.append(alphabet[(buffer shr bits) and 31])
            }
        }
        if (bits > 0) output.append(alphabet[(buffer shl (5 - bits)) and 31])
        return output.toString()
    }
}
