package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Test

class RustiteLogSanitizerTest {
    @Test
    fun stripsQueryAndFragment() {
        assertEquals("https://example.com/account", RustiteLogSanitizer.sanitizeUrl(
            "https://example.com/account?token=secret#section"
        ))
    }

    @Test
    fun stripsCredentialsAndQuery() {
        assertEquals("https://example.com/private", RustiteLogSanitizer.sanitizeUrl(
            "https://user:password@example.com/private?session=secret"
        ))
    }
}
