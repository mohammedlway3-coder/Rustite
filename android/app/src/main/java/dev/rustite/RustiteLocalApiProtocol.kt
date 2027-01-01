package dev.rustite

import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Strict protocol validation shared by Rustite's future local component broker.
 *
 * This class deliberately performs no I/O and grants no permissions. Transport,
 * caller identity, token expiry, and user approval must be enforced by the broker.
 */
internal object RustiteLocalApiProtocol {
    const val VERSION = "rustite.local.v1"
    const val MAX_REQUEST_CHARS = 16 * 1024

    data class Request(
        val requestId: String,
        val service: String,
        val params: JSONObject
    )

    data class Failure(val code: String, val message: String)

    fun parse(raw: String): Result<Request> {
        if (raw.length > MAX_REQUEST_CHARS) {
            return Result.failure(IllegalArgumentException("request_too_large"))
        }
        return try {
            val json = JSONObject(raw)
            require(json.optString("protocol") == VERSION) { "unsupported_protocol" }
            val requestId = json.optString("requestId")
            require(requestId.matches(Regex("^[A-Za-z0-9._-]{1,80}$"))) { "invalid_request_id" }
            val service = json.optString("service")
            require(service in SUPPORTED_SERVICES) { "unknown_service" }
            val params = json.optJSONObject("params") ?: JSONObject()
            validateParams(service, params)
            Result.success(Request(requestId, service, params))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    fun success(requestId: String, result: JSONObject = JSONObject()): JSONObject =
        JSONObject()
            .put("protocol", VERSION)
            .put("requestId", requestId)
            .put("ok", true)
            .put("result", result)

    fun error(requestId: String, code: String, message: String): JSONObject =
        JSONObject()
            .put("protocol", VERSION)
            .put("requestId", requestId)
            .put("ok", false)
            .put("error", JSONObject().put("code", code).put("message", message))

    fun requiredCapability(service: String): String? = when (service) {
        "browser.open" -> "browser.open"
        "browser.context.read" -> "browser.context.read"
        "component.list" -> "component.list"
        "component.call" -> "component.call"
        "file.share" -> "file.share"
        "device.info.read" -> "device.info.read"
        "network.status.read" -> "network.status.read"
        "clipboard.write" -> "clipboard.write"
        else -> null
    }

    private val SUPPORTED_SERVICES = setOf(
        "browser.open",
        "browser.context.read",
        "component.list",
        "component.call",
        "file.share",
        "device.info.read",
        "network.status.read",
        "clipboard.write"
    )

    private fun validateParams(service: String, params: JSONObject) {
        when (service) {
            "browser.open" -> {
                val rawUrl = params.optString("url")
                require(rawUrl.length in 1..4096) { "invalid_url" }
                val uri = try { URI(rawUrl) } catch (_: Exception) {
                    throw IllegalArgumentException("invalid_url")
                }
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                require(scheme == "https" || scheme == "http") { "unsupported_url_scheme" }
                require(!uri.host.isNullOrBlank()) { "invalid_url_host" }
                require(uri.userInfo == null) { "url_credentials_not_allowed" }
                val destination = params.optString("destination", "tab")
                require(destination == "tab" || destination == "void") { "invalid_destination" }
            }
            "component.call" -> {
                val target = params.optString("targetComponent")
                val targetService = params.optString("targetService")
                require(target.matches(Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$"))) {
                    "invalid_target_component"
                }
                require(targetService.matches(Regex("^[a-z][a-z0-9]*(\\.[a-z][a-z0-9-]*){0,5}$"))) {
                    "invalid_target_service"
                }
                require(params.optJSONObject("payload") != null) { "missing_payload" }
            }
            "file.share" -> {
                val uri = params.optString("contentUri")
                require(uri.startsWith("content://") && uri.length <= 2048) { "invalid_content_uri" }
            }
            "browser.context.read", "component.list", "device.info.read", "network.status.read" -> Unit
            "clipboard.write" -> {
                val text = params.optString("text")
                require(text.length <= 16 * 1024) { "clipboard_text_too_large" }
                require(text.isNotEmpty()) { "clipboard_text_empty" }
            }
        }
    }
}
