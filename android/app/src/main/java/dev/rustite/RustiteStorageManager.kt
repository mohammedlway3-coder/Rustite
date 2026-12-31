package dev.rustite

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.nio.file.Files

/**
 * Read-only storage accounting for Rustite-managed areas.
 *
 * Browser profiles are framework/engine-owned and deliberately remain in place:
 * moving them can break cookies, IndexedDB, logins, and session state. Cache
 * measurements are informational; only the explicit cache-clear action mutates
 * browser cache data.
 */
object RustiteStorageManager {
    data class Report(
        val internalCacheBytes: Long,
        val externalCacheBytes: Long,
        val websiteResourceCacheBytes: Long,
        val geckoProfileBytes: Long,
        val webViewDataBytes: Long,
        val otherFilesBytes: Long,
        val databaseBytes: Long,
        val sharedPreferencesBytes: Long
    ) {
        val engineManagedBytes: Long
            get() = geckoProfileBytes + webViewDataBytes
    }

    fun measure(context: Context): Report {
        val root = File(context.applicationInfo.dataDir)
        val files = context.filesDir
        val gecko = File(files, "mozilla")
        val webView = File(root, "app_webview")
        return Report(
            internalCacheBytes = directoryBytes(context.cacheDir),
            externalCacheBytes = directoryBytes(context.externalCacheDir),
            websiteResourceCacheBytes = websiteResourceCacheBytes(context),
            geckoProfileBytes = directoryBytes(gecko),
            webViewDataBytes = directoryBytes(webView),
            otherFilesBytes = directoryBytesExcept(files, setOf("mozilla")),
            databaseBytes = directoryBytes(File(root, "databases")),
            sharedPreferencesBytes = directoryBytes(File(root, "shared_prefs"))
        )
    }

    private fun websiteCacheDirectory(context: Context): File =
        File(File(context.applicationInfo.dataDir, "app_webview/Default"), "Cache")

    fun websiteResourceCacheBytes(context: Context): Long =
        directoryBytes(websiteCacheDirectory(context))

    /**
     * Called only after the user explicitly chooses "Clear website resource cache".
     * WebView's clearCache(true) clears regenerable resources, not cookies or site databases.
     */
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

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun directoryBytesExcept(directory: File, excludedNames: Set<String>): Long {
        if (!directory.exists() || !directory.isDirectory || Files.isSymbolicLink(directory.toPath())) return 0L
        return directory.listFiles()?.filterNot { it.name in excludedNames }?.sumOf { directoryBytes(it) } ?: 0L
    }

    private fun directoryBytes(file: File?): Long {
        if (file == null || !file.exists() || Files.isSymbolicLink(file.toPath())) return 0L
        if (RustiteNative.available) {
            return directoryBytesWithFallback(
                nativeMeasure = { RustiteNative.directoryBytesNative(file.absolutePath) },
                fallbackMeasure = { directoryBytesFallback(file) }
            )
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
}

/** A negative JNI result is an error sentinel, not a zero-byte directory. */
internal fun directoryBytesWithFallback(
    nativeMeasure: () -> Long,
    fallbackMeasure: () -> Long
): Long {
    val nativeBytes = try {
        nativeMeasure()
    } catch (_: UnsatisfiedLinkError) {
        -1L
    } catch (_: SecurityException) {
        -1L
    }
    return if (nativeBytes >= 0L) nativeBytes else fallbackMeasure().coerceAtLeast(0L)
}
