package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MarketplaceUrlValidationTest {
    @Test
    fun acceptsCanonicalRawGitHubUrls() {
        val url = validateTrustedMarketplaceUrl(
            "https://raw.githubusercontent.com/mohammedlway3-coder/Rustite-Modules/main/index.json"
        )

        assertEquals("https", url.protocol)
        assertEquals("raw.githubusercontent.com", url.host)
    }

    @Test
    fun acceptsApprovedGitHubReleaseHosts() {
        assertEquals(
            "github.com",
            validateTrustedMarketplaceUrl("https://github.com/owner/repo/releases/download/v1/app.apk").host
        )
        assertEquals(
            "release-assets.githubusercontent.com",
            validateTrustedMarketplaceUrl("https://release-assets.githubusercontent.com/assets/app.apk").host
        )
        assertEquals(
            "objects.githubusercontent.com",
            validateTrustedMarketplaceUrl("https://objects.githubusercontent.com/assets/app.apk").host
        )
    }

    @Test
    fun rejectsPlainHttp() {
        assertThrows(IllegalArgumentException::class.java) {
            validateTrustedMarketplaceUrl("http://raw.githubusercontent.com/owner/repo/file")
        }
    }

    @Test
    fun rejectsUntrustedAndLookalikeHosts() {
        assertThrows(IllegalArgumentException::class.java) {
            validateTrustedMarketplaceUrl("https://evil.example/app.apk")
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateTrustedMarketplaceUrl("https://raw.githubusercontent.com.evil.example/app.apk")
        }
    }

    @Test
    fun rejectsCredentialsAndNonstandardPorts() {
        assertThrows(IllegalArgumentException::class.java) {
            validateTrustedMarketplaceUrl("https://user@raw.githubusercontent.com/owner/repo/file")
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateTrustedMarketplaceUrl("https://raw.githubusercontent.com:8443/owner/repo/file")
        }
    }
}
