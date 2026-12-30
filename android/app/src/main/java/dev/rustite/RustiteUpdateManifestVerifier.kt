package dev.rustite

import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Verifies the signed update manifest before any version, URL, or checksum is trusted. */
internal object RustiteUpdateManifestVerifier {
    private const val KEY_ID = "rustite-updates-2026-12"
    private const val PINNED_PUBLIC_KEY = "MCowBQYDK2VwAyEAEStikknXk7ZKUMLCILGXtkSSbr3P8KUtYao70SuSATQ="

    fun verify(document: JSONObject) {
        val signatureObject = document.optJSONObject("signature")
            ?: throw SecurityException("Update manifest signature is missing")
        if (signatureObject.optString("algorithm") != "Ed25519") throw SecurityException("Unsupported update signature algorithm")
        if (signatureObject.optString("keyId") != KEY_ID) throw SecurityException("Update manifest uses an untrusted signing key")
        val signature = try { Base64.getDecoder().decode(signatureObject.getString("value")) }
            catch (_: Exception) { throw SecurityException("Update manifest signature is malformed") }
        if (signature.size != 64) throw SecurityException("Ed25519 update signature must be 64 bytes")
        val unsigned = JSONObject(document.toString()).apply { remove("signature") }
        val canonical = canonicalJson(unsigned).toByteArray(Charsets.UTF_8)
        val publicKeyInfo = SubjectPublicKeyInfo.getInstance(Base64.getDecoder().decode(PINNED_PUBLIC_KEY))
        val rawPublicKey = publicKeyInfo.publicKeyData.bytes
        if (rawPublicKey.size != 32) throw SecurityException("Pinned update public key is invalid")
        val verifier = Ed25519Signer()
        verifier.init(false, Ed25519PublicKeyParameters(rawPublicKey, 0))
        verifier.update(canonical, 0, canonical.size)
        if (!verifier.verifySignature(signature)) throw SecurityException("Update manifest signature is invalid")
    }

    private fun quote(value: String): String {
        val out = StringBuilder(value.length + 2).append('"')
        for (character in value) {
            when (character) {
                '"' -> out.append('\\').append('"')
                '\\' -> out.append('\\').append('\\')
                '\b' -> out.append('\\').append('b')
                '\u000c' -> out.append('\\').append('f')
                '\n' -> out.append('\\').append('n')
                '\r' -> out.append('\\').append('r')
                '\t' -> out.append('\\').append('t')
                else -> if (character.code < 0x20) {
                    out.append('\\').append('u').append(character.code.toString(16).padStart(4, '0'))
                } else out.append(character)
            }
        }
        return out.append('"').toString()
    }

    private fun canonicalJson(value: Any?): String = when {
        value == null || value == JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().toList().sorted()
            .joinToString(",", "{", "}") { key -> quote(key) + ":" + canonicalJson(value.get(key)) }
        value is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
        value is String -> quote(value)
        value is Boolean -> if (value) "true" else "false"
        value is Number -> {
            val raw = value.toString()
            if (raw.contains('.') || raw.contains('e', true)) throw SecurityException("Non-integer update metadata numbers are not allowed")
            raw.toLong().toString()
        }
        else -> throw IllegalArgumentException("Unsupported update metadata value")
    }
}
