package dev.rustite

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Opens supported identity-provider pages outside WebView, preferring an
 * ephemeral Custom Tab when the selected browser supports it.
 *
 * WebView cookies are not shared with Custom Tabs. Ephemeral session data is
 * discarded when the tab closes.
 */
object RustiteAuthorizationTabs {
    fun isAuthorizationUrl(uri: Uri): Boolean {
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        val path = uri.path.orEmpty().lowercase()
        return when (host) {
            "auth.openai.com",
            "accounts.google.com",
            "appleid.apple.com",
            "login.microsoftonline.com" -> true
            "chatgpt.com" -> path == "/login" || path.startsWith("/auth/")
            "github.com" -> path.startsWith("/login") || path.startsWith("/session")
            else -> false
        }
    }

    fun launch(context: Context, uri: Uri) {
        val provider = try {
            CustomTabsClient.getPackageName(context, null)
        } catch (_: Exception) {
            null
        }
        val ephemeralSupported = try {
            provider != null &&
                CustomTabsClient.isEphemeralBrowsingSupported(context, provider)
        } catch (_: Exception) {
            false
        }

        try {
            if (provider == null) {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                return
            }
            val tabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                .setEphemeralBrowsingEnabled(ephemeralSupported)
                .build()
            tabsIntent.intent.setPackage(provider)
            tabsIntent.launchUrl(context, uri)
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: Exception) {
                Toast.makeText(context, "No browser can open this sign-in page.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
