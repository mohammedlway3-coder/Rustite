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
    @Test
    fun hostServicesAreHandledByRustiteRatherThanComponentHandlers() {
        val sessions = RustiteLocalApiSessions()
        val broker = RustiteLocalApiBroker(sessions)
        broker.registerHostService("browser.open") { caller, params ->
            JSONObject()
                .put("openedBy", caller)
                .put("url", params.getString("url"))
        }
        val token = sessions.issue("dev.rustite.extension", setOf("browser.open"))
        val params = JSONObject()
            .put("url", "https://example.org/")
            .put("destination", "tab")

        val response = broker.dispatch(
            "dev.rustite.extension",
            token,
            request("browser.open", params)
        )
        assertTrue(response.getBoolean("ok"))
        assertEquals(
            "dev.rustite.extension",
            response.getJSONObject("result").getString("openedBy")
        )
        assertEquals(
            "https://example.org/",
            response.getJSONObject("result").getString("url")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun arbitraryHostServicesCannotBeRegistered() {
        RustiteLocalApiBroker(RustiteLocalApiSessions())
            .registerHostService("filesystem.root") { _, _ -> JSONObject() }
    }

    @Test
    fun clipboardAndNetworkServicesAreRoutedThroughRustiteHostHandlers() {
        val sessions = RustiteLocalApiSessions()
        val broker = RustiteLocalApiBroker(sessions)
        var clipboardText = ""
        broker.registerHostService("clipboard.write") { _, params ->
            clipboardText = params.getString("text")
            JSONObject().put("written", true).put("characters", clipboardText.length)
        }
        broker.registerHostService("network.status.read") { _, _ ->
            JSONObject().put("wifi", true).put("validatedInternet", true)
        }

        val clipboardToken = sessions.issue("dev.rustite.extension", setOf("clipboard.write"))
        val clipboard = broker.dispatch(
            "dev.rustite.extension",
            clipboardToken,
            request("clipboard.write", JSONObject().put("text", "Rustite integration"))
        )
        assertTrue(clipboard.getBoolean("ok"))
        assertEquals("Rustite integration", clipboardText)

        val networkToken = sessions.issue("dev.rustite.network-observatory", setOf("network.status.read"))
        val network = broker.dispatch(
            "dev.rustite.network-observatory",
            networkToken,
            request("network.status.read")
        )
        assertTrue(network.getBoolean("ok"))
        assertTrue(network.getJSONObject("result").getBoolean("wifi"))
    }

}
