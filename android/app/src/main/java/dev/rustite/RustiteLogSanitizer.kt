package dev.rustite

import java.net.URI

/**
 * Redacts common credential formats before diagnostics are persisted or sent to Logcat.
 * Logs are useful for debugging, but must never become a second place where credentials live.
 */
internal object RustiteLogSanitizer {
    private val authorizationHeaders = Regex(
        """(?i)(authorization\s*[:=]\s*)[^\r\n]+"""
    )
    private val sensitiveAssignments = Regex(
        """(?i)(["']?(?:password|passwd|access_token|id_token|refresh_token|authorization|api[_-]?key|client_secret|client[_-]?token|session[_-]?token)["']?\s*[:=]\s*["']?)[^"'\s,;}&]+"""
    )
    private val querySecrets = Regex(
        """(?i)([?&#](?:code|token|key|session|auth|state|signature|sig)=)[^&#\s]+"""
    )
    private val bearerCredentials = Regex(
        """(?i)\b(Bearer\s+)[A-Za-z0-9._~+/-]+=*"""
    )
    private val cookieHeaders = Regex(
        """(?i)\b(cookie|set-cookie)\s*:\s*[^\r\n]+"""
    )
    private val apiKeyPrefixes = Regex("""\b(?:sk-[A-Za-z0-9_-]{12,}|gh[pousr]_[A-Za-z0-9]{20,})\b""")

    fun sanitizeUrl(value: String): String {
        val uri = runCatching { URI(value) }.getOrNull()
        val rawScheme = Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(value)?.groupValues?.get(1)?.lowercase()
        val scheme = uri?.scheme?.lowercase() ?: rawScheme
        if (uri != null && (scheme == "http" || scheme == "https")) {
            val host = uri.host
            if (!host.isNullOrBlank()) {
                val port = if (uri.port >= 0) ":" + uri.port else ""
                return scheme + "://" + host + port + (uri.rawPath ?: "")
            }
        }
        // Non-web URLs may contain an entire HTML document or other sensitive payload.
        // Log only the scheme, never the data/file URI body.
        if (!scheme.isNullOrBlank()) return "$scheme:[redacted]"
        return value.substringBefore('?').substringBefore('#')
            .replace(Regex("(?i)(https?://)[^/@\\s]+@"), "$1")
    }

    fun sanitize(value: String): String = value
        .replace(authorizationHeaders, "$1[REDACTED]")
        .replace(sensitiveAssignments, "$1[REDACTED]")
        .replace(querySecrets, "$1[REDACTED]")
        .replace(bearerCredentials, "$1[REDACTED]")
        .replace(cookieHeaders, "$1: [REDACTED]")
        .replace(apiKeyPrefixes, "[REDACTED]")
}
