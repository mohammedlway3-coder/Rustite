package dev.rustite

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Read-only liveness and identity probe for the five first-party companion packages. */
internal object RustiteSentinelModuleProbe {
    data class Result(val packageName: String, val componentId: String, val state: String, val detail: String, val risk: Int)
    private data class Target(val packageName: String, val componentId: String)
    private val targets = listOf(
        Target("dev.rustite.companion.deviceobservatory", "dev.rustite.modules.device-observatory"),
        Target("dev.rustite.companion.qrstudio", "dev.rustite.modules.qr-studio"),
        Target("dev.rustite.companion.filepilot", "dev.rustite.modules.file-pilot"),
        Target("dev.rustite.companion.voicenotes", "dev.rustite.modules.voice-notes"),
        Target("dev.rustite.companion.networkobservatory", "dev.rustite.modules.network-observatory")
    )

    fun scan(context: Context, timeoutMillis: Long = 2_000L): List<Result> =
        targets.map { target -> probe(context, target, timeoutMillis) }

    private fun probe(context: Context, target: Target, timeoutMillis: Long): Result {
        val ownSigner = signerDigest(context, context.packageName)
            ?: return Result(target.packageName, target.componentId, "NOT VERIFIED",
                "Rustite signing identity is unavailable; module identity comparison was skipped.", 2)
        val installedSigner = signerDigest(context, target.packageName)
            ?: return Result(target.packageName, target.componentId, "NOT INSTALLED",
                "The companion package is not installed or its signing metadata is unavailable.", 0)
        if (!MessageDigest.isEqual(ownSigner.toByteArray(), installedSigner.toByteArray())) {
            return Result(target.packageName, target.componentId, "SIGNER MISMATCH",
                "The installed package does not share Rustite's expected companion signing identity. No ping was sent.", 3)
        }

        val nonceBytes = ByteArray(24).also(SecureRandom()::nextBytes)
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes)
        val latch = CountDownLatch(1)
        var code = Int.MIN_VALUE
        var raw: String? = null
        val intent = Intent("dev.rustite.action.SENTINEL_MODULE_PING")
            .setClassName(target.packageName, "dev.rustite.companion.sdk.RustiteSentinelPingReceiver")
            .putExtra("dev.rustite.extra.SENTINEL_NONCE", nonce)
            .putExtra("dev.rustite.extra.SENTINEL_EXPECTED_PACKAGE", target.packageName)

        try {
            context.sendOrderedBroadcast(
                intent,
                "dev.rustite.permission.LOCAL_API",
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, resultIntent: Intent?) {
                        code = resultCode
                        raw = resultData
                        latch.countDown()
                    }
                },
                Handler(Looper.getMainLooper()),
                0, null, null
            )
            if (!latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                return Result(target.packageName, target.componentId, "NO RESPONSE",
                    "The installed package did not answer Sentinel's authenticated ping within " + timeoutMillis + " ms. Deep inspection was skipped.", 1)
            }
        } catch (error: Exception) {
            return Result(target.packageName, target.componentId, "PROBE FAILED",
                "Android could not complete the module ping: " + error.javaClass.simpleName + ". Deep inspection was skipped.", 1)
        }

        val response = runCatching { JSONObject(raw.orEmpty()) }.getOrNull()
        val valid = code == 731 &&
            response != null &&
            response.optString("protocol") == "rustite.sentinel.ping.v1" &&
            response.optString("nonce") == nonce &&
            response.optString("package") == target.packageName &&
            response.optString("componentId") == target.componentId &&
            response.optLong("versionCode", -1L) > 0L
        return if (valid) {
            Result(target.packageName, target.componentId, "PING VERIFIED",
                "The expected signed companion package answered the fresh challenge. Reported versionCode " + response!!.optLong("versionCode") + ".", 0)
        } else {
            Result(target.packageName, target.componentId, "INVALID RESPONSE",
                "The ping response was missing, malformed, stale, or did not match the expected package/component identity. Deep inspection was skipped.", 2)
        }
    }

    private fun signerDigest(context: Context, packageName: String): String? = runCatching {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else if (Build.VERSION.SDK_INT >= 28) {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        val certs = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.map { it.toByteArray() }.orEmpty()
        }
        if (certs.size != 1) return null
        MessageDigest.getInstance("SHA-256").digest(certs.single())
            .joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
