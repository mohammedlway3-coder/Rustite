package dev.rustite

import org.json.JSONArray
import org.json.JSONObject

/**
 * Process-wide Local API runtime shared by Rustite activities.
 *
 * Only Rustite-owned handlers are registered here. HTML components receive a
 * short-lived grant after the user approves the displayed capability.
 */
internal object RustiteLocalApiRuntime {
    val sessions = RustiteLocalApiSessions()
    val broker = RustiteLocalApiBroker(sessions)

    init {
        broker.registerHostService("component.list") { caller, _ ->
            JSONObject()
                .put("caller", caller)
                .put("components", JSONArray(broker.installedComponents().toList()))
        }
    }
}
