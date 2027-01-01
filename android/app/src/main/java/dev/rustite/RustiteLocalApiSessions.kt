package dev.rustite

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory, component-scoped Local API grants.
 *
 * Tokens are intentionally process-local and expire automatically. Callers must
 * authenticate the Android package/signing certificate and obtain user approval
 * before invoking [issue]. This class does not perform either operation itself.
 */
internal class RustiteLocalApiSessions(
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {
    data class Grant internal constructor(
        val componentId: String,
        val capabilities: Set<String>,
        val expiresAtMillis: Long
    )

    private data class Session(val grant: Grant)

    private val sessions = ConcurrentHashMap<String, Session>()

    /** Creates a high-entropy bearer token for a previously approved component. */
    fun issue(
        componentId: String,
        approvedCapabilities: Set<String>,
        lifetimeMillis: Long = DEFAULT_LIFETIME_MILLIS
    ): String {
        require(isValidComponentId(componentId)) { "invalid_component_id" }
        require(approvedCapabilities.isNotEmpty()) { "empty_capabilities" }
        require(approvedCapabilities.all { it in ALLOWED_CAPABILITIES }) { "unknown_capability" }
        require(lifetimeMillis in 1_000L..MAX_LIFETIME_MILLIS) { "invalid_lifetime" }

        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val grant = Grant(
            componentId = componentId,
            capabilities = approvedCapabilities.toSet(),
            expiresAtMillis = clockMillis() + lifetimeMillis
        )
        sessions[token] = Session(grant)
        return token
    }

    /** Returns a grant only when the token is live and contains the requested capability. */
    fun authorize(token: String, componentId: String, capability: String): Grant? {
        if (token.isBlank() || token.length > MAX_TOKEN_CHARS) return null
        val session = sessions[token] ?: return null
        val grant = session.grant
        if (clockMillis() >= grant.expiresAtMillis) {
            sessions.remove(token, session)
            return null
        }
        if (grant.componentId != componentId || capability !in grant.capabilities) return null
        return grant
    }

    fun revoke(token: String): Boolean = sessions.remove(token) != null

    fun revokeComponent(componentId: String): Int {
        var removed = 0
        sessions.entries.toList().forEach { entry ->
            if (entry.value.grant.componentId == componentId &&
                sessions.remove(entry.key, entry.value)
            ) removed++
        }
        return removed
    }

    fun clear() = sessions.clear()

    internal fun activeSessionCount(): Int {
        pruneExpired()
        return sessions.size
    }

    private fun pruneExpired() {
        val now = clockMillis()
        sessions.entries.toList().forEach { entry ->
            if (now >= entry.value.grant.expiresAtMillis) {
                sessions.remove(entry.key, entry.value)
            }
        }
    }

    private fun isValidComponentId(value: String): Boolean =
        value.matches(Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$"))

    companion object {
        private const val TOKEN_BYTES = 32
        private const val MAX_TOKEN_CHARS = 128
        private const val DEFAULT_LIFETIME_MILLIS = 5 * 60 * 1000L
        private const val MAX_LIFETIME_MILLIS = 15 * 60 * 1000L
        private val ALLOWED_CAPABILITIES = setOf(
            "browser.open",
            "browser.context.read",
            "component.list",
            "component.call",
            "file.share",
            "device.info.read",
            "network.status.read",
            "clipboard.write"
        )
    }
}
