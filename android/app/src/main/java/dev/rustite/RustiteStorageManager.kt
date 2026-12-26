package dev.rustite

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.nio.file.Files

/** Conservative cache accounting. Only Rustite-owned rustite_tmp files are auto-deleted. */
object RustiteStorageManager {
    data class Report(
        val internalCacheBytes: Long,
        val externalCacheBytes: Long,
        val ownedTemporaryBytes: Long,
        val websiteResourceCacheBytes: Long
    )

    private const val TEMP_DIRECTORY = "rustite_tmp"
    private const val OWNED_TEMP_SOFT_LIMIT_BYTES = 32L * 1024L * 1024L
    private const val WEBSITE_CACHE_SOFT_LIMIT_BYTES = 128L * 1024L * 1024L

    fun measure(context: Context): Report {
        val internal = context.cacheDir
        val external = context.externalCacheDir
        val internalBytes = directoryBytes(internal)
        val externalBytes = directoryBytes(external)
        val ownedBytes = directoryBytes(File(internal, TEMP_DIRECTORY)) +
            directoryBytes(external?.let { File(it, TEMP_DIRECTORY) })
        return Report(internalBytes, externalBytes, ownedBytes, websiteResourceCacheBytes(context))
    }

    fun cleanOwnedTemporaryFilesIfOverBudget(context: Context): Long {
        val internal = File(context.cacheDir, TEMP_DIRECTORY)
        val external = context.externalCacheDir?.let { File(it, TEMP_DIRECTORY) }

        // One native call checks the combined budget and cleans only if it is exceeded.
        if (RustiteNative.available) {
            try {
                return RustiteNative.cleanDirectoriesIfOverBudgetNative(
                    internal.absolutePath,
                    external?.absolutePath.orEmpty(),
                    OWNED_TEMP_SOFT_LIMIT_BYTES
                ).coerceAtLeast(0L)
            } catch (_: UnsatisfiedLinkError) {
                // Keep the Kotlin fallback for devices/builds without the native entry point.
            } catch (_: SecurityException) {
                // Keep the Kotlin fallback if filesystem access is restricted.
            }
        }

        val internalBytes = directoryBytes(internal)
        val externalBytes = directoryBytes(external)
        if (internalBytes + externalBytes <= OWNED_TEMP_SOFT_LIMIT_BYTES) return 0L
        return cleanOwnedTemporaryFiles(context)
    }

    private fun websiteCacheDirectory(context: Context): File =
        File(File(context.applicationInfo.dataDir, "app_webview/Default"), "Cache")

    fun websiteResourceCacheBytes(context: Context): Long =
        directoryBytes(websiteCacheDirectory(context))

    fun cleanWebsiteResourceCacheIfOverBudget(
        context: Context,
        activeWebView: WebView? = null,
        measuredBytesBefore: Long? = null
    ): Long {
        val bytes = measuredBytesBefore ?: websiteResourceCacheBytes(context)
        if (bytes <= WEBSITE_CACHE_SOFT_LIMIT_BYTES) return 0L
        clearWebsiteResourceCache(context, activeWebView, measuredBytesBefore = bytes)
        return bytes
    }

    fun clearWebsiteResourceCache(
        context: Context,
        activeWebView: WebView? = null,
        measuredBytesBefore: Long? = null
    ): Long {
        val bytesBefore = measuredBytesBefore ?: websiteResourceCacheBytes(context)
        val cleaner = activeWebView ?: WebView(context)
        try {
            cleaner.clearCache(true)
        } finally {
            if (activeWebView == null) cleaner.destroy()
        }
        return bytesBefore
    }

    fun cleanOwnedTemporaryFiles(context: Context): Long {
        val internal = File(context.cacheDir, TEMP_DIRECTORY)
        val external = context.externalCacheDir?.let { File(it, TEMP_DIRECTORY) }
        val before = directoryBytes(internal) + directoryBytes(external)
        deleteChildrenWithoutFollowingLinks(internal)
        if (external != null) deleteChildrenWithoutFollowingLinks(external)
        return before - (directoryBytes(internal) + directoryBytes(external))
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun directoryBytes(file: File?): Long {
        if (file == null || !file.exists() || Files.isSymbolicLink(file.toPath())) return 0L
        if (RustiteNative.available) {
            try {
                return RustiteNative.directoryBytesNative(file.absolutePath).coerceAtLeast(0L)
            } catch (_: UnsatisfiedLinkError) {
                // Keep the app functional if a device cannot load the optional native library.
            } catch (_: SecurityException) {
                // Fall through to the conservative Kotlin implementation.
            }
        }
        return directoryBytesFallback(file)
    }

    private fun directoryBytesFallback(file: File): Long {
        if (!file.exists() || Files.isSymbolicLink(file.toPath())) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { child ->
            if (Files.isSymbolicLink(child.toPath())) 0L else directoryBytesFallback(child)
        } ?: 0L
    }

    private fun deleteChildrenWithoutFollowingLinks(directory: File) {
        if (Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory) return
        directory.listFiles()?.forEach { child ->
            if (Files.isSymbolicLink(child.toPath())) {
                child.delete()
            } else if (child.isDirectory) {
                deleteChildrenWithoutFollowingLinks(child)
                child.delete()
            } else {
                child.delete()
            }
        }
    }
}
