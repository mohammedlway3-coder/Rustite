package dev.rustite

import java.net.URI

/** Removes credentials, query parameters, and fragments before URLs enter diagnostic logs. */
internal object RustiteLogSanitizer {
    fun sanitizeUrl(value: String): String {
        val uri = runCatching { URI(value) }.getOrNull()
        val host = uri?.host
        if (uri != null && !host.isNullOrBlank()) {
            val port = if (uri.port >= 0) ":" + uri.port else ""
            return (uri.scheme ?: "https") + "://" + host + port + (uri.rawPath ?: "")
        }
        return value.substringBefore('?').substringBefore('#')
            .replace(Regex("(?i)(https?://)[^/@\\s]+@"), "$1")
    }
}
