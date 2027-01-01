package dev.rustite

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebViewAssetLoader
import java.io.File
import java.io.ByteArrayInputStream

/**
 * Rustite-owned HTML component host.
 *
 * It never resolves an HTML file through ACTION_VIEW or an external viewer.
 * Only a component already installed in Rustite's private extension directory
 * can be opened, and all document/network navigation is blocked.
 */
class RustiteWebComponentActivity : Activity() {
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val componentId = intent.getStringExtra(EXTRA_COMPONENT_ID).orEmpty()
        if (!componentId.matches(COMPONENT_ID)) {
            finishWithMessage("Invalid Rustite component identifier.")
            return
        }

        val root = File(filesDir, "rustite-extensions/$componentId").canonicalFile
        val entry = File(root, "index.html").canonicalFile
        if (!entry.isFile || !entry.toPath().startsWith(root.toPath())) {
            finishWithMessage("This Rustite HTML extension is not installed or has no index.html entry point.")
            return
        }

        val loader = WebViewAssetLoader.Builder()
            .setDomain(ASSET_DOMAIN)
            .addPathHandler("/extensions/", WebViewAssetLoader.InternalStoragePathHandler(this, File(filesDir, "rustite-extensions")))
            .build()

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val uri = request.url
                    if (uri.scheme == "https" && uri.host == ASSET_DOMAIN &&
                        uri.path?.startsWith("/extensions/$componentId/") == true
                    ) return loader.shouldInterceptRequest(uri)
                    return blockedResponse()
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val uri = request.url
                    return !(uri.scheme == "https" && uri.host == ASSET_DOMAIN &&
                        uri.path?.startsWith("/extensions/$componentId/") == true)
                }
            }
        }

        val rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0D0D11.toInt())
        }
        rootView.addView(TextView(this).apply {
            text = "RUSTITE EXTENSION  ·  $componentId"
            textSize = 12f
            setTextColor(0xFFE27A8B.toInt())
            setPadding(16, 12, 16, 12)
        })
        rootView.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(rootView)
        webView.loadUrl("https://$ASSET_DOMAIN/extensions/$componentId/index.html")
    }

    private fun finishWithMessage(message: String) {
        setContentView(TextView(this).apply {
            text = message
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(24, 32, 24, 24)
        })
    }

    private fun blockedResponse() = WebResourceResponse(
        "text/plain", "UTF-8", 403, "Blocked by Rustite extension sandbox",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(ByteArray(0))
    )

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_COMPONENT_ID = "dev.rustite.extra.WEB_COMPONENT_ID"
        private const val ASSET_DOMAIN = "appassets.androidplatform.net"
        private val COMPONENT_ID = Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$")
    }
}
