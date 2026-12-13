package dev.rustite

/**
 * Optional Rust-backed filesystem scanner. The Kotlin implementation remains the
 * fallback so unsupported devices or debug builds without JNI binaries still work.
 */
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
}
