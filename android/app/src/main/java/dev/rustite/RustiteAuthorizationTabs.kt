package dev.rustite

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Opens ChatGPT and identity-provider pages in the user's regular browser
 * profile. ChatGPT rejects many embedded WebView sign-in flows, and a
 * non-ephemeral Custom Tab can reuse the browser's existing login.
 *
 * Browser cookies are not copied into Rustite's WebView. Authenticated
 * ChatGPT browsing therefore stays in the browser-backed tab.
 */
object RustiteAuthorizationTabs {
    fun isChatGPTUrl(uri: Uri): Boolean {
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        return host == "chatgpt.com" ||
            host.endsWith(".chatgpt.com") ||
            host == "chat.openai.com"
    }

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
        try {
            if (provider == null) {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                return
            }
            val tabsIntent = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                .setEphemeralBrowsingEnabled(false)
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
