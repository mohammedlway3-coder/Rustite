package dev.rustite

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Strict parser for standard otpauth://totp provisioning URIs.
 * It never logs or persists the input URI; callers pass the decoded fields directly to the vault.
 */
internal object OtpAuthUriParser {
    data class Provisioning(
        val issuer: String,
        val account: String,
        val secretBase32: String,
        val algorithm: String,
        val digits: Int,
        val periodSeconds: Int
    )

    fun parse(value: String): Provisioning {
        require(value.length in 1..4096) { "QR code data is empty or too large" }
        val uri = try { URI(value.trim()) } catch (_: Exception) {
            throw IllegalArgumentException("This is not a valid authenticator QR code")
        }
        require(uri.scheme?.equals("otpauth", ignoreCase = true) == true &&
            uri.host?.equals("totp", ignoreCase = true) == true &&
            uri.rawUserInfo == null && uri.port == -1 && uri.rawFragment == null
        ) { "Only standard TOTP authenticator QR codes are supported" }

        val rawLabel = uri.rawPath?.removePrefix("/")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Authenticator QR code has no account label")
        val label = decodePath(rawLabel)
        val colon = label.indexOf(':')
        val labelIssuer = if (colon >= 0) label.substring(0, colon).trim() else ""
        val account = if (colon >= 0) label.substring(colon + 1).trim() else label.trim()
        require(account.isNotBlank() && account.length <= 160 && account.none { it.isISOControl() }) {
            "Invalid account label in QR code"
        }

        val params = linkedMapOf<String, String>()
        val rawQuery = uri.rawQuery ?: throw IllegalArgumentException("Authenticator QR code has no setup secret")
        rawQuery.split('&').forEach { part ->
            if (part.isEmpty()) return@forEach
            val split = part.indexOf('=')
            val key = decode(if (split >= 0) part.substring(0, split) else part).lowercase(Locale.ROOT)
            val paramValue = decode(if (split >= 0) part.substring(split + 1) else "")
            require(key.isNotBlank() && !params.containsKey(key)) { "Authenticator QR code contains duplicate parameters" }
            params[key] = paramValue
        }

        val secretValue = params["secret"]
            ?: throw IllegalArgumentException("Authenticator QR code has no setup secret")
        val secret = normalizeBase32Secret(secretValue)
        require(secret.length in 16..256) { "Authenticator QR code has an invalid secret length" }

        val queryIssuer = params["issuer"]?.trim().orEmpty()
        require(labelIssuer.isBlank() || queryIssuer.isBlank() ||
            labelIssuer.equals(queryIssuer, ignoreCase = true)
        ) { "Authenticator QR code has conflicting issuer names" }
        val issuer = queryIssuer.ifBlank { labelIssuer }
        require(issuer.isNotBlank() && issuer.length <= 80 && issuer.none { it.isISOControl() }) {
            "Authenticator QR code has an invalid service name"
        }

        val algorithm = params["algorithm"]?.uppercase(Locale.ROOT) ?: "SHA1"
        require(algorithm in setOf("SHA1", "SHA256", "SHA512")) {
            "This authenticator QR code uses an unsupported algorithm"
        }
        val digits = params["digits"]?.toIntOrNull() ?: 6
        require(digits == 6 || digits == 8) { "This authenticator QR code uses an unsupported code length" }
        val period = params["period"]?.toIntOrNull() ?: 30
        require(period in 1..300) { "This authenticator QR code uses an unsupported time period" }

        return Provisioning(issuer, account, secret, algorithm, digits, period)
    }

    private fun decodePath(value: String): String = decode(value.replace("+", "%2B"))

    private fun decode(value: String): String =
        try { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }
        catch (_: Exception) { throw IllegalArgumentException("Authenticator QR code contains invalid text encoding") }
}

internal fun normalizeBase32Secret(value: String): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    val compactRaw = value.filterNot { it == ' ' || it == '-' }
    require(compactRaw.length in 1..256 &&
        compactRaw.all { it in alphabet || it in "abcdefghijklmnopqrstuvwxyz" || it == '=' }
    ) { "Base32 secret contains invalid characters or length" }
    val compact = compactRaw.uppercase(Locale.ROOT)
    val clean = compact.trimEnd('=')
    val padding = compact.length - clean.length
    require(clean.isNotEmpty() && clean.all { it in alphabet }) { "Invalid Base32 secret" }
    require(compact.drop(clean.length).all { it == '=' }) { "Invalid Base32 padding" }

    val remainder = clean.length % 8
    require(remainder in setOf(0, 2, 4, 5, 7)) { "Invalid Base32 length" }
    val expectedPadding = when (remainder) {
        0 -> 0
        2 -> 6
        4 -> 4
        5 -> 3
        7 -> 1
        else -> error("Invalid Base32 length")
    }
    require(padding == 0 || (padding == expectedPadding && compact.length % 8 == 0)) {
        "Invalid Base32 padding length"
    }

    val remainingBits = (clean.length * 5) % 8
    if (remainingBits > 0) {
        val lastValue = alphabet.indexOf(clean.last())
        require((lastValue and ((1 shl remainingBits) - 1)) == 0) {
            "Non-canonical Base32 encoding"
        }
    }
    return clean
}
