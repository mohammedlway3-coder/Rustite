package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Test

class VoidNavigationPolicyTest {
    @Test
    fun keepsOnlyValidHttpUrlsInTheWebViewNavigationPath() {
        assertEquals(VoidNavigationKind.WEB, classifyVoidNavigation("https://example.com/path"))
        assertEquals(VoidNavigationKind.WEB, classifyVoidNavigation("http://localhost:8080/"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("https://user@example.com/path"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("https:example.com"))
    }

    @Test
    fun allowsOnlyTheExpectedExternalSchemes() {
        assertEquals(VoidNavigationKind.EXTERNAL, classifyVoidNavigation("mailto:help@example.com"))
        assertEquals(VoidNavigationKind.EXTERNAL, classifyVoidNavigation("tel:+15551234567"))
        assertEquals(VoidNavigationKind.EXTERNAL, classifyVoidNavigation("sms:+15551234567"))
        assertEquals(VoidNavigationKind.EXTERNAL, classifyVoidNavigation("geo:37.7,-122.4"))
    }

    @Test
    fun preservesBlankPopupDocumentsButBlocksActiveAndLocalSchemes() {
        assertEquals(VoidNavigationKind.ABOUT_BLANK, classifyVoidNavigation("about:blank"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("javascript:alert(1)"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("data:text/html,hello"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("file:///data/local/tmp/page.html"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("intent://example"))
        assertEquals(VoidNavigationKind.BLOCKED, classifyVoidNavigation("not a URL"))
    }
}
