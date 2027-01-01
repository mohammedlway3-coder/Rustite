package dev.rustite

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import java.security.MessageDigest

/** Explicit approval for the currently supported read-only companion capability. */
class RustiteCompanionApprovalActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = intent.getIntExtra(EXTRA_UID, -1)
        val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val id = intent.getStringExtra(EXTRA_COMPONENT).orEmpty()
        val service = intent.getStringExtra(EXTRA_SERVICE).orEmpty()
        val publicKey = intent.getStringExtra(EXTRA_PUBLIC_KEY).orEmpty()
        val packages = packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        val digest = certificateDigest(packageName)
        if (uid < 0 || pkg !in packages || service !in setOf("component.list", "browser.open", "file.share", "device.info.read", "network.status.read", "clipboard.write") || digest == null ||
            !RustiteCallerIdentity.verify(this, uid, pkg, digest) ||
            RustiteCompanionRegistry.componentId(pkg) != id ||
            !RustiteCompanionAuthentication.isValidPublicKey(publicKey)) { finish(); return }
        AlertDialog.Builder(this)
            .setTitle("Allow Rustite companion?")
            .setMessage("$pkg requests the ${service} capability and wants to register its installation-specific Android Keystore signing key. component.list and device/network status are read-only; browser.open opens a URL; file.share shares a selected file; clipboard.write replaces clipboard text. Future requests will require a fresh signed proof every two seconds. This grant is limited to the requested capability.")
            .setNegativeButton("Deny") { _, _ -> finish() }
            .setPositiveButton("Allow once") { _, _ ->
                val callerKey = "$uid:$pkg"
                RustiteCompanionAuthentication.register(this, callerKey, publicKey)
                RustiteCompanionGrants.approve(callerKey, id, service)
                finish()
            }
            .setOnCancelListener { finish() }
            .show()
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
    companion object {
        const val EXTRA_UID = "dev.rustite.extra.CALLER_UID"
        const val EXTRA_PACKAGE = "dev.rustite.extra.CALLER_PACKAGE"
        const val EXTRA_COMPONENT = "dev.rustite.extra.COMPONENT_ID"
        const val EXTRA_SERVICE = "dev.rustite.extra.SERVICE"
        const val EXTRA_PUBLIC_KEY = "dev.rustite.extra.PUBLIC_KEY"
    }
}
