package dev.rustite

import android.content.Context
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** Verifies per-installation P-256 proofs and rejects replayed request IDs. */
internal object RustiteCompanionAuthentication {
    private const val PREFS = "rustite_companion_authentication"
    private const val MAX_SLOT_SKEW = 1L
    private val usedRequests = ConcurrentHashMap<String, Long>()

    fun registeredKey(context: Context, callerKey: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(prefKey(callerKey), null)

    fun register(context: Context, callerKey: String, publicKey: String) {
        require(decodePublicKey(publicKey) != null) { "invalid_companion_public_key" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(prefKey(callerKey), publicKey).apply()
    }

    fun revoke(context: Context, callerKey: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(prefKey(callerKey)).apply()
        usedRequests.keys.removeAll { it.startsWith("$callerKey:") }
    }

    fun verify(context: Context, callerKey: String, componentId: String, request: JSONObject): Boolean {
        val auth = request.optJSONObject("auth") ?: return false
        val suppliedKey = auth.optString("publicKey")
        val registered = registeredKey(context, callerKey) ?: return false
        if (!constantTimeEquals(suppliedKey, registered)) return false

        val slot = auth.optLong("timeSlot", Long.MIN_VALUE)
        val currentSlot = System.currentTimeMillis() / 2_000L
        if (slot == Long.MIN_VALUE || kotlin.math.abs(currentSlot - slot) > MAX_SLOT_SKEW) return false

        val requestId = request.optString("requestId")
        val service = request.optString("service")
        val protocol = request.optString("protocol")
        val params = request.optJSONObject("params") ?: JSONObject()
        if (requestId.isBlank() || requestId.length > 128 || protocol != "rustite.local.v1") return false
        val canonical = listOf(protocol, componentId, requestId, service, params.toString(), slot.toString())
            .joinToString("\n")
        val signatureBytes = runCatching {
            Base64.getUrlDecoder().decode(auth.optString("signature"))
        }.getOrNull() ?: return false
        val publicKey = decodePublicKey(registered) ?: return false
        val valid = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey)
                update(canonical.toByteArray(Charsets.UTF_8))
                verify(signatureBytes)
            }
        }.getOrDefault(false)
        if (!valid) return false

        pruneReplayCache()
        val replayKey = "$callerKey:$requestId"
        return usedRequests.putIfAbsent(replayKey, System.currentTimeMillis()) == null
    }

    private fun decodePublicKey(value: String) = runCatching {
        val bytes = Base64.getUrlDecoder().decode(value)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }.getOrNull()

    private fun prefKey(callerKey: String) =
        "key_" + MessageDigest.getInstance("SHA-256")
            .digest(callerKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun pruneReplayCache() {
        val cutoff = System.currentTimeMillis() - 60_000L
        usedRequests.entries.removeAll { it.value < cutoff }
    }
}
