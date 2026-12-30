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
    fun redactsNonWebUriPayloads() {
        assertEquals("data:[redacted]", RustiteLogSanitizer.sanitizeUrl("data:text/html,<html>private content</html>"))
        assertEquals("file:[redacted]", RustiteLogSanitizer.sanitizeUrl("file:///data/user/0/app/private.txt"))
    }

    @Test
    fun stripsCredentialsAndQuery() {
        assertEquals("https://example.com/private", RustiteLogSanitizer.sanitizeUrl(
            "https://user:password@example.com/private?session=secret"
        ))
    }
}
