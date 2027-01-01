package dev.rustite

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RustiteLocalApiBrokerTest {
    private fun request(service: String, params: JSONObject = JSONObject()): String =
        JSONObject()
            .put("protocol", RustiteLocalApiProtocol.VERSION)
            .put("requestId", "test-1")
            .put("service", service)
            .put("params", params)
            .toString()

    @Test
    fun dispatchRequiresCapabilityAndRegisteredHandler() {
        val sessions = RustiteLocalApiSessions()
        val broker = RustiteLocalApiBroker(sessions)
        broker.register(
            "dev.rustite.demo",
            setOf("component.list"),
            mapOf("component.list" to RustiteLocalApiBroker.Handler { _, _ ->
                JSONObject().put("count", 2)
            })
        )
        val token = sessions.issue("dev.rustite.demo", setOf("component.list"))

        val allowed = broker.dispatch("dev.rustite.demo", token, request("component.list"))
        assertTrue(allowed.getBoolean("ok"))
        assertEquals(2, allowed.getJSONObject("result").getInt("count"))

        val denied = broker.dispatch("dev.rustite.demo", token, request("device.info.read"))
        assertFalse(denied.getBoolean("ok"))
        assertEquals("permission_denied", denied.getJSONObject("error").getString("code"))
    }

    @Test
    fun componentCallsAreRoutedOnlyToDeclaredTargetServices() {
        val sessions = RustiteLocalApiSessions()
        val broker = RustiteLocalApiBroker(sessions)
        broker.register(
            "dev.rustite.source",
            setOf("component.call"),
            mapOf("component.call" to RustiteLocalApiBroker.Handler { _, _ -> JSONObject() })
        )
        var receivedCaller = ""
        broker.register(
            "dev.rustite.target",
            setOf("palette.create"),
            mapOf("palette.create" to RustiteLocalApiBroker.Handler { caller, payload ->
                receivedCaller = caller
                JSONObject().put("accepted", payload.optString("color") == "#123456")
            })
        )
        val token = sessions.issue("dev.rustite.source", setOf("component.call"))
        val params = JSONObject()
            .put("targetComponent", "dev.rustite.target")
            .put("targetService", "palette.create")
            .put("payload", JSONObject().put("color", "#123456"))

        val response = broker.dispatch("dev.rustite.source", token, request("component.call", params))
        assertTrue(response.getBoolean("ok"))
        assertTrue(response.getJSONObject("result").getBoolean("accepted"))
        assertEquals("dev.rustite.source", receivedCaller)
    }

    @Test
    fun unregisterRevokesSessionsAndRemovesServices() {
        val sessions = RustiteLocalApiSessions()
        val broker = RustiteLocalApiBroker(sessions)
        broker.register(
            "dev.rustite.demo",
            setOf("component.list"),
            mapOf("component.list" to RustiteLocalApiBroker.Handler { _, _ -> JSONObject() })
        )
        val token = sessions.issue("dev.rustite.demo", setOf("component.list"))
        broker.unregister("dev.rustite.demo")

        assertTrue(broker.installedComponents().isEmpty())
        assertFalse(broker.dispatch("dev.rustite.demo", token, request("component.list")).getBoolean("ok"))
    }

    @Test
    fun mismatchedHandlerDeclarationsAreRejected() {
        val broker = RustiteLocalApiBroker(RustiteLocalApiSessions())
        try {
            broker.register(
                "dev.rustite.demo",
                setOf("component.list"),
                emptyMap()
            )
            fail("Expected handler mismatch to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertEquals("handler_service_mismatch", expected.message)
        }
    }
}
