package dev.rustite

import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * Enables Android Credential Manager-backed WebAuthn in Rustite WebViews
 * when the installed Android System WebView supports the feature.
 *
 * Passkeys remain subject to the relying party's Digital Asset Links
 * association. This does not bypass third-party sign-in restrictions.
 */
object RustiteWebAuth {
    fun enable(webView: WebView): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            return false
        }
        return try {
            WebSettingsCompat.setWebAuthenticationSupport(
                webView.settings,
                WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP
            )
            true
        } catch (_: Exception) {
            false
        }
    }
}
