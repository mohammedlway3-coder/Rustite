package dev.rustite

import android.os.Build

/**
 * Chooses the best ABI this device can run from the ABI-specific Rustite APKs
 * published by the updater. Keep this list aligned with the release workflow.
 */
object RustiteAbiSelector {
    private val supportedReleaseAbis = setOf(
        "arm64-v8a",
        "armeabi-v7a",
        "x86_64",
        "x86"
    )

    fun preferredAbi(supportedAbis: Array<String> = Build.SUPPORTED_ABIS): String? =
        supportedAbis.firstOrNull { it in supportedReleaseAbis }

    fun apkAssetName(abi: String): String? =
        if (abi in supportedReleaseAbis) "Rustite-$abi.apk" else null

    fun preferredApkAssetName(supportedAbis: Array<String> = Build.SUPPORTED_ABIS): String? =
        preferredAbi(supportedAbis)?.let(::apkAssetName)
}
