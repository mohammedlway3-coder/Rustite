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
        val packages = packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        val digest = certificateDigest(packageName)
        if (uid < 0 || pkg !in packages || digest == null ||
            !RustiteCallerIdentity.verify(this, uid, pkg, digest) ||
            RustiteCompanionRegistry.componentId(pkg) != id) { finish(); return }
        AlertDialog.Builder(this)
            .setTitle("Allow Rustite companion?")
            .setMessage("$pkg requests access to the list of components registered with Rustite. This temporary grant is limited to that read-only capability.")
            .setNegativeButton("Deny") { _, _ -> RustiteCompanionGrants.revoke("$uid:$pkg"); finish() }
            .setPositiveButton("Allow once") { _, _ -> RustiteCompanionGrants.approve("$uid:$pkg", id); finish() }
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
    }
}
