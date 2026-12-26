package dev.rustite

/** Optional Rust-backed filesystem operations with Kotlin fallbacks. */
internal object RustiteNative {
    val available: Boolean = try {
        System.loadLibrary("rustite_native")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    external fun directoryBytesNative(path: String): Long

    external fun cleanDirectoriesIfOverBudgetNative(
        firstPath: String,
        secondPath: String,
        limitBytes: Long
    ): Long
}
