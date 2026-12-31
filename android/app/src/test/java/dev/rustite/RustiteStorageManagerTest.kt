package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RustiteStorageManagerTest {
    @Test
    fun formatsStorageMeasurementsAtUsefulBoundaries() {
        assertEquals("0 B", RustiteStorageManager.formatBytes(0L))
        assertEquals("1.0 KB", RustiteStorageManager.formatBytes(1024L))
        assertEquals("1.0 MB", RustiteStorageManager.formatBytes(1024L * 1024L))
        assertEquals("1.00 GB", RustiteStorageManager.formatBytes(1024L * 1024L * 1024L))
    }

    @Test
    fun usesSuccessfulNativeMeasurement() {
        var fallbackCalled = false

        val bytes = directoryBytesWithFallback(
            nativeMeasure = { 4096L },
            fallbackMeasure = {
                fallbackCalled = true
                12L
            }
        )

        assertEquals(4096L, bytes)
        assertFalse(fallbackCalled)
    }

    @Test
    fun fallsBackWhenNativeReturnsNegativeErrorSentinel() {
        val bytes = directoryBytesWithFallback(
            nativeMeasure = { -1L },
            fallbackMeasure = { 123L }
        )

        assertEquals(123L, bytes)
    }

    @Test
    fun fallsBackWhenNativeEntryPointIsUnavailable() {
        val bytes = directoryBytesWithFallback(
            nativeMeasure = { throw UnsatisfiedLinkError("missing JNI symbol") },
            fallbackMeasure = { 55L }
        )

        assertEquals(55L, bytes)
    }

    @Test
    fun fallsBackWhenNativeMeasurementIsDenied() {
        val bytes = directoryBytesWithFallback(
            nativeMeasure = { throw SecurityException("denied") },
            fallbackMeasure = { 77L }
        )

        assertEquals(77L, bytes)
    }

    @Test
    fun fallbackResultCannotBeNegative() {
        val bytes = directoryBytesWithFallback(
            nativeMeasure = { -1L },
            fallbackMeasure = { -9L }
        )

        assertEquals(0L, bytes)
    }
}
