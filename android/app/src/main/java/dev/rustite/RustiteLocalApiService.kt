package dev.rustite

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import org.json.JSONObject
import java.security.MessageDigest

/** Binder endpoint. The Binder UID is authoritative; client-supplied identity is ignored. */
class RustiteLocalApiService : Service() {
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_REQUEST) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            val response = dispatch(Binder.getCallingUid(), data.readString().orEmpty())
            reply?.writeNoException()
            reply?.writeString(response)
            return true
        }
    }
    override fun onBind(intent: Intent?): IBinder = endpoint

    private fun dispatch(uid: Int, raw: String): String {
        if (uid == Process.myUid() || raw.length > 16 * 1024) return error("unknown", "request_rejected")
        val request = runCatching { JSONObject(raw) }.getOrNull() ?: return error("unknown", "invalid_request")
        val id = request.optString("requestId", "unknown")
        val packages = packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        if (packages.size != 1) return error(id, "caller_identity_denied")
        val packageName = packages.single()
        val expected = certificateDigest(applicationInfo.packageName) ?: return error(id, "host_identity_unavailable")
        if (!RustiteCallerIdentity.verify(this, uid, packageName, expected))
            return error(id, "caller_identity_denied")
        val componentId = RustiteCompanionRegistry.componentId(packageName)
            ?: return error(id, "component_not_registered")
        val service = request.optString("service")
        if (service !in setOf("component.list", "browser.open", "file.share", "device.info.read", "network.status.read", "clipboard.write")) return error(id, "service_not_enabled")
        val key = "$uid:$packageName"
        val auth = request.optJSONObject("auth") ?: return error(id, "missing_request_proof")
        val publicKey = auth.optString("publicKey")
        val registeredKey = RustiteCompanionAuthentication.registeredKey(this, key)
        if (registeredKey == null || registeredKey != publicKey) {
            startActivity(Intent(this, RustiteCompanionApprovalActivity::class.java)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_UID, uid)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_PACKAGE, packageName)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_COMPONENT, componentId)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_SERVICE, service)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_PUBLIC_KEY, publicKey)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            return error(id, "approval_required")
        }
        if (!RustiteCompanionAuthentication.verify(this, key, componentId, request))
            return error(id, "request_proof_invalid_or_replayed")

        val token = RustiteCompanionGrants.token(key)
        if (token == null || RustiteLocalApiRuntime.sessions.authorize(token, componentId, service) == null) {
            startActivity(Intent(this, RustiteCompanionApprovalActivity::class.java)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_UID, uid)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_PACKAGE, packageName)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_COMPONENT, componentId)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_SERVICE, service)
                .putExtra(RustiteCompanionApprovalActivity.EXTRA_PUBLIC_KEY, publicKey)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            return error(id, "approval_required")
        }
        return RustiteLocalApiRuntime.broker.dispatch(componentId, token, raw).toString()
    }

    private fun certificateDigest(name: String): String? = runCatching {
        val certs = if (android.os.Build.VERSION.SDK_INT >= 28) {
            packageManager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(name, PackageManager.GET_SIGNATURES).signatures?.map { it.toByteArray() }.orEmpty()
        }
        if (certs.size != 1) return null
        MessageDigest.getInstance("SHA-256").digest(certs.single()).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun error(id: String, code: String) =
        RustiteLocalApiProtocol.error(id, code, "Rustite rejected the companion request").toString()

    companion object {
        const val TRANSACTION_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 41
        const val DESCRIPTOR = "dev.rustite.localapi.companion"
    }
}

internal object RustiteCompanionRegistry {
    private val packageToComponent = mapOf(
        "dev.rustite.companion.deviceobservatory" to "dev.rustite.modules.device-observatory",
        "dev.rustite.companion.qrstudio" to "dev.rustite.modules.qr-studio",
        "dev.rustite.companion.filepilot" to "dev.rustite.modules.file-pilot",
        "dev.rustite.companion.voicenotes" to "dev.rustite.modules.voice-notes",
        "dev.rustite.companion.networkobservatory" to "dev.rustite.modules.network-observatory"
    )
    fun componentId(packageName: String): String? = packageToComponent[packageName]
    fun entries(): Map<String, String> = packageToComponent.toMap()
}

internal object RustiteCompanionGrants {
    private val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val capabilities = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private val lock = Any()

    fun token(key: String): String? = tokens[key]

    fun approve(key: String, id: String, service: String) = synchronized(lock) {
        val granted = capabilities.getOrPut(key) { mutableSetOf() }
        granted.add(service)
        tokens.remove(key)?.let(RustiteLocalApiRuntime.sessions::revoke)
        tokens[key] = RustiteLocalApiRuntime.sessions.issue(id, granted.toSet())
    }

    fun revoke(key: String) = synchronized(lock) {
        capabilities.remove(key)
        tokens.remove(key)?.let(RustiteLocalApiRuntime.sessions::revoke)
    }
}
