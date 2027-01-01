package dev.rustite

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * In-process request router for the Local API.
 *
 * Android/HTML transports must authenticate the caller and obtain a session
 * token before calling dispatch. Registered handlers are owned by Rustite;
 * components never register executable code directly into this broker.
 */
internal class RustiteLocalApiBroker(
    private val sessions: RustiteLocalApiSessions
) {
    fun interface Handler {
        fun handle(callerComponentId: String, params: JSONObject): JSONObject
    }

    data class ServiceKey(val componentId: String, val service: String)

    private data class Registration(
        val services: Set<String>,
        val handlers: Map<String, Handler>
    )

    private val registrations = ConcurrentHashMap<String, Registration>()
    private val hostHandlers = ConcurrentHashMap<String, Handler>()

    /** Register a Rustite-owned host service, such as browser.open or component.list. */
    fun registerHostService(service: String, handler: Handler) {
        require(service in HOST_SERVICES) { "unsupported_host_service" }
        hostHandlers[service] = handler
    }

    fun unregisterHostService(service: String) {
        hostHandlers.remove(service)
    }

    /** Register Rustite-owned handlers for a verified, installed component. */
    fun register(
        componentId: String,
        declaredServices: Set<String>,
        handlers: Map<String, Handler>
    ) {
        require(componentId.matches(COMPONENT_ID_PATTERN)) { "invalid_component_id" }
        require(declaredServices.isNotEmpty()) { "empty_service_list" }
        require(declaredServices.all { it.matches(SERVICE_PATTERN) }) { "invalid_service_name" }
        require(handlers.keys == declaredServices) { "handler_service_mismatch" }
        registrations[componentId] = Registration(declaredServices.toSet(), handlers.toMap())
    }

    fun unregister(componentId: String) {
        registrations.remove(componentId)
        sessions.revokeComponent(componentId)
    }

    fun installedComponents(): Set<String> = registrations.keys.toSortedSet()

    fun declaredServices(componentId: String): Set<String> =
        registrations[componentId]?.services ?: emptySet()

    /**
     * Validates the envelope, checks the caller's scoped grant, and routes the
     * request. A component.call request is routed only to a registered target
     * service, and the target handler receives the original caller ID.
     */
    fun dispatch(componentId: String, token: String, rawRequest: String): JSONObject {
        val parsed = RustiteLocalApiProtocol.parse(rawRequest)
        if (parsed.isFailure) {
            return RustiteLocalApiProtocol.error(
                "unknown",
                "invalid_request",
                parsed.exceptionOrNull()?.message ?: "Request validation failed"
            )
        }
        val request = parsed.getOrThrow()
        val capability = RustiteLocalApiProtocol.requiredCapability(request.service)
            ?: return RustiteLocalApiProtocol.error(request.requestId, "unknown_service", "Service is not supported")
        if (sessions.authorize(token, componentId, capability) == null) {
            return RustiteLocalApiProtocol.error(request.requestId, "permission_denied", "A valid component grant is required")
        }

        return try {
            val result = if (request.service == "component.call") {
                routeComponentCall(componentId, request.params)
            } else {
                val handler = if (request.service in HOST_SERVICES) {
                    hostHandlers[request.service]
                } else {
                    registrations[componentId]?.handlers?.get(request.service)
                } ?: return RustiteLocalApiProtocol.error(request.requestId, "service_unavailable", "This service is not registered")
                handler.handle(componentId, request.params)
            }
            RustiteLocalApiProtocol.success(request.requestId, result)
        } catch (_: SecurityException) {
            RustiteLocalApiProtocol.error(request.requestId, "permission_denied", "The requested operation was denied")
        } catch (_: Exception) {
            RustiteLocalApiProtocol.error(request.requestId, "service_error", "The requested service could not complete")
        }
    }

    private fun routeComponentCall(callerComponentId: String, params: JSONObject): JSONObject {
        val targetId = params.getString("targetComponent")
        val targetService = params.getString("targetService")
        val target = registrations[targetId] ?: throw IllegalArgumentException("target_not_installed")
        require(targetService in target.services) { "target_service_not_declared" }
        val handler = target.handlers[targetService] ?: throw IllegalStateException("target_handler_unavailable")
        val payload = params.getJSONObject("payload")
        return handler.handle(callerComponentId, JSONObject(payload.toString()))
    }

    companion object {
        private val HOST_SERVICES = setOf(
            "browser.open",
            "browser.context.read",
            "component.list",
            "file.share",
            "device.info.read",
            "network.status.read",
            "clipboard.write"
        )
        private val COMPONENT_ID_PATTERN = Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$")
        private val SERVICE_PATTERN = Regex("^[a-z][a-z0-9]*(\\.[a-z][a-z0-9-]*){0,5}$")
    }
}
