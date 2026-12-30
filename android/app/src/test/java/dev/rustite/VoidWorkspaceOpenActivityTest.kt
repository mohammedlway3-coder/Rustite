package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CancellationException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class VoidWorkspaceOpenActivityTest {
    @Test
    fun boundedCopyPreservesContentWithinLimit() {
        val source = "encrypted workspace".toByteArray()
        val output = ByteArrayOutputStream()

        val copied = copyVoidInputBounded(ByteArrayInputStream(source), output, source.size.toLong())

        assertEquals(source.size.toLong(), copied)
        assertEquals(source.toList(), output.toByteArray().toList())
    }

    @Test
    fun boundedCopyRejectsOversizedInputBeforeWritingOverflow() {
        val output = ByteArrayOutputStream()

        assertThrows(IllegalArgumentException::class.java) {
            copyVoidInputBounded(ByteArrayInputStream(ByteArray(9)), output, 8)
        }

        assertEquals(0, output.size())
    }

    @Test
    fun boundedCopyAllowsEmptyInputAtZeroLimit() {
        val output = ByteArrayOutputStream()

        assertEquals(0L, copyVoidInputBounded(ByteArrayInputStream(ByteArray(0)), output, 0))
        assertEquals(0, output.size())
    }

    @Test
    fun boundedCopyStopsWhenItsOwnerIsCancelled() {
        val output = ByteArrayOutputStream()

        assertThrows(CancellationException::class.java) {
            copyVoidInputBounded(
                ByteArrayInputStream(ByteArray(64)),
                output,
                64,
                shouldCancel = { true }
            )
        }

        assertEquals(0, output.size())
    }
}
