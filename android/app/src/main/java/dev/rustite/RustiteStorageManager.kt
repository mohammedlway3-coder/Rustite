package dev.rustite

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.nio.file.Files

/**
 * Reports the standard Android/WebView cache and offers an explicit user-triggered
 * cache clear. Rustite does not run a custom cache quota or purge cache at startup.
 */
object RustiteStorageManager {
    data class Report(
        val internalCacheBytes: Long,
        val externalCacheBytes: Long,
        val websiteResourceCacheBytes: Long
    )

    fun measure(context: Context): Report = Report(
        internalCacheBytes = directoryBytes(context.cacheDir),
        externalCacheBytes = directoryBytes(context.externalCacheDir),
        websiteResourceCacheBytes = websiteResourceCacheBytes(context)
    )

    private fun websiteCacheDirectory(context: Context): File =
        File(File(context.applicationInfo.dataDir, "app_webview/Default"), "Cache")

    fun websiteResourceCacheBytes(context: Context): Long =
        directoryBytes(websiteCacheDirectory(context))

    /**
     * Called only after the user explicitly chooses "Clear website resource cache".
     * WebView's clearCache(true) clears resources, not cookies or site databases.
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
