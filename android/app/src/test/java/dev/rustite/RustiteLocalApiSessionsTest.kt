package dev.rustite

import org.junit.Assert.*
import org.junit.Test

class RustiteLocalApiSessionsTest {
    @Test
    fun tokenIsScopedToComponentAndCapability() {
        val sessions = RustiteLocalApiSessions()
        val token = sessions.issue("dev.rustite.demo", setOf("browser.open"))

        assertNotNull(sessions.authorize(token, "dev.rustite.demo", "browser.open"))
        assertNull(sessions.authorize(token, "dev.rustite.other", "browser.open"))
        assertNull(sessions.authorize(token, "dev.rustite.demo", "file.share"))
    }

    @Test
    fun tokenExpiresAndCannotBeReused() {
        var now = 10_000L
        val sessions = RustiteLocalApiSessions(clockMillis = { now })
        val token = sessions.issue(
            "dev.rustite.demo",
            setOf("component.list"),
            lifetimeMillis = 1_000L
        )

        assertNotNull(sessions.authorize(token, "dev.rustite.demo", "component.list"))
        now += 1_000L
        assertNull(sessions.authorize(token, "dev.rustite.demo", "component.list"))
        assertEquals(0, sessions.activeSessionCount())
    }

    @Test
    fun revokingOneComponentDoesNotRevokeAnother() {
        val sessions = RustiteLocalApiSessions()
        val first = sessions.issue("dev.rustite.first", setOf("component.list"))
        val second = sessions.issue("dev.rustite.second", setOf("component.list"))

        assertEquals(1, sessions.revokeComponent("dev.rustite.first"))
        assertNull(sessions.authorize(first, "dev.rustite.first", "component.list"))
        assertNotNull(sessions.authorize(second, "dev.rustite.second", "component.list"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownCapabilitiesAreRejected() {
        RustiteLocalApiSessions().issue("dev.rustite.demo", setOf("filesystem.root"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun excessiveLifetimeIsRejected() {
        RustiteLocalApiSessions().issue(
            "dev.rustite.demo",
            setOf("component.list"),
            lifetimeMillis = 15 * 60 * 1000L + 1
        )
    }
}
