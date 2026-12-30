package dev.rustite

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Locale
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
    fun add(issuer: String, account: String, secretBase32: String): Entry =
        add(issuer, account, secretBase32, 6, 30, "SHA1")

    @Synchronized
    fun add(
        issuer: String,
        account: String,
        secretBase32: String,
        digits: Int,
        periodSeconds: Int,
        algorithm: String
    ): Entry {
        val normalized = normalizeBase32Secret(secretBase32)
        val secret = decodeBase32(normalized)
        val secretSize = secret.size
        val encodedSecret = try { encodeBase32(secret) } finally { secret.fill(0) }
        require(secretSize in 10..128) { "Authenticator secret must decode to 10 to 128 bytes" }
        val normalizedIssuer = issuer.trim()
        val normalizedAccount = account.trim()
        require(normalizedIssuer.isNotBlank() && normalizedIssuer.length <= 80 &&
            normalizedIssuer.none { it.isISOControl() }) {
            "Issuer must contain 1 to 80 characters"
        }
        require(normalizedAccount.isNotBlank() && normalizedAccount.length <= 160 &&
            normalizedAccount.none { it.isISOControl() }) {
            "Account must contain 1 to 160 characters"
        }
        require(digits == 6 || digits == 8) { "Unsupported authenticator code length" }
        require(periodSeconds in 1..300) { "Unsupported authenticator time period" }
        val normalizedAlgorithm = algorithm.uppercase(Locale.ROOT)
        require(normalizedAlgorithm in setOf("SHA1", "SHA256", "SHA512")) { "Unsupported authenticator algorithm" }
        val entries = readEntries().toMutableList()
        require(entries.size < MAX_ENTRIES) { "Authenticator vault is full" }
        val entry = Entry(
            id = randomId(),
            issuer = normalizedIssuer,
            account = normalizedAccount,
            secretBase32 = encodedSecret,
            digits = digits,
            periodSeconds = periodSeconds,
            algorithm = normalizedAlgorithm
        )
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
        val secret = decodeBase32(entry.secretBase32)
        val value = try {
            Totp.generate(secret, epochSeconds, entry.digits, entry.periodSeconds, entry.algorithm)
        } finally {
            secret.fill(0)
        }
        return Code(value, (entry.periodSeconds - (epochSeconds % entry.periodSeconds)).toInt())
    }

    @Synchronized
    fun codes(epochSeconds: Long = System.currentTimeMillis() / 1000L): Map<String, Code> {
        require(epochSeconds >= 0) { "TOTP time cannot be negative" }
        return readEntries().associate { entry ->
            val secret = decodeBase32(entry.secretBase32)
            val value = try {
                Totp.generate(secret, epochSeconds, entry.digits, entry.periodSeconds, entry.algorithm)
            } finally {
                secret.fill(0)
            }
            entry.id to Code(
                value,
                (entry.periodSeconds - (epochSeconds % entry.periodSeconds)).toInt()
            )
        }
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
            require(iv.size == 12) { "Invalid authenticator vault IV" }
            require(ciphertext.size >= 16) { "Authenticator vault ciphertext is truncated" }
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(createIfMissing = false), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            val json = try { String(plaintext, Charsets.UTF_8) } finally { plaintext.fill(0) }
            val array = JSONArray(json)
            require(array.length() <= MAX_ENTRIES) { "Authenticator vault has too many entries" }
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val entry = Entry(
                        id = item.getString("id"),
                        issuer = item.getString("issuer"),
                        account = item.getString("account"),
                        secretBase32 = item.getString("secret"),
                        digits = item.optInt("digits", 6),
                        periodSeconds = item.optInt("period", 30),
                        algorithm = item.optString("algorithm", "SHA1")
                    )
                    require(entry.id.isNotBlank() && entry.issuer.isNotBlank() && entry.issuer.length <= 80 &&
                        entry.issuer.none { it.isISOControl() } &&
                        entry.account.isNotBlank() && entry.account.length <= 160 &&
                        entry.account.none { it.isISOControl() })
                    require(entry.digits == 6 || entry.digits == 8)
                    require(entry.periodSeconds in 1..300)
                    require(entry.algorithm in setOf("SHA1", "SHA256", "SHA512"))
                    val decodedSecret = decodeBase32(entry.secretBase32)
                    try {
                        require(decodedSecret.size in 10..128)
                    } finally {
                        decodedSecret.fill(0)
                    }
                    add(entry)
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
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(createIfMissing = true))
        val plaintext = array.toString().toByteArray(Charsets.UTF_8)
        val encrypted = try { cipher.doFinal(plaintext) } finally { plaintext.fill(0) }
        val editor = preferences.edit()
            .putString(PREF_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(PREF_CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
        check(editor.commit()) { "Could not persist authenticator vault" }
    }

    private fun getOrCreateKey(createIfMissing: Boolean): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) throw SecurityException("Authenticator vault key is missing; encrypted data was preserved")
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
        require(value.length <= 256) { "Base32 secret is too long" }
        val clean = normalizeBase32Secret(value)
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
        require(bits == 0 || (buffer and ((1 shl bits) - 1)) == 0) { "Non-canonical Base32 encoding" }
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


/** Pure RFC 6238 implementation, separated so JVM tests need no Android runtime. */
internal object Totp {
    fun generate(secret: ByteArray, epochSeconds: Long, digits: Int = 6,
                 periodSeconds: Int = 30, algorithm: String = "SHA1"): String {
        require(secret.isNotEmpty()) { "TOTP secret is empty" }
        require(epochSeconds >= 0) { "TOTP time cannot be negative" }
        require(digits == 6 || digits == 8) { "Unsupported TOTP digit count" }
        require(periodSeconds in 1..300) { "Unsupported TOTP period" }
        val macAlgorithm = when (algorithm) {
            "SHA1" -> "HmacSHA1"
            "SHA256" -> "HmacSHA256"
            "SHA512" -> "HmacSHA512"
            else -> throw IllegalArgumentException("Unsupported TOTP algorithm")
        }
        val counterBytes = ByteBuffer.allocate(8).putLong(epochSeconds / periodSeconds).array()
        val mac = Mac.getInstance(macAlgorithm)
        mac.init(javax.crypto.spec.SecretKeySpec(secret, macAlgorithm))
        val hash = mac.doFinal(counterBytes)
        return try {
            val offset = hash[hash.lastIndex].toInt() and 0x0f
            val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
                ((hash[offset + 1].toInt() and 0xff) shl 16) or
                ((hash[offset + 2].toInt() and 0xff) shl 8) or
                (hash[offset + 3].toInt() and 0xff)
            val modulus = if (digits == 6) 1_000_000 else 100_000_000
            (binary % modulus).toString().padStart(digits, '0')
        } finally {
            hash.fill(0)
            counterBytes.fill(0)
        }
    }
}
