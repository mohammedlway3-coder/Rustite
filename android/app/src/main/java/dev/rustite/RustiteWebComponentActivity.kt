package dev.rustite

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.io.ByteArrayInputStream
import org.json.JSONObject

/**
 * Rustite-owned HTML component host.
 *
 * The extension runs only from Rustite's private installation directory.
 * Network/document navigation is blocked. The JS bridge is main-frame only,
 * origin checked, and grants only component.list for the current launch.
 */
class RustiteWebComponentActivity : Activity() {
    private lateinit var webView: WebView
    private var componentId: String = ""
    private var sessionToken: String? = null
    private val grantedCapabilities = mutableSetOf<String>()
    private var consentPending = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        componentId = intent.getStringExtra(EXTRA_COMPONENT_ID).orEmpty()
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
                    if (isAllowedExtensionUrl(uri)) return loader.shouldInterceptRequest(uri)
                    return blockedResponse()
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    !isAllowedExtensionUrl(request.url)

                override fun onPageFinished(view: WebView, url: String) {
                    if (isAllowedExtensionUrl(Uri.parse(url))) injectBridgeShim()
                }
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                webView,
                BRIDGE_OBJECT,
                setOf("https://$ASSET_DOMAIN"),
            ) { view, message, sourceOrigin, isMainFrame, replyProxy ->
                handleBridgeMessage(view, message.data.orEmpty(), sourceOrigin, isMainFrame, replyProxy)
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

    private fun isAllowedExtensionUrl(uri: Uri): Boolean =
        uri.scheme == "https" && uri.host == ASSET_DOMAIN &&
            uri.path?.startsWith("/extensions/$componentId/") == true

    private fun injectBridgeShim() {
        val script = """
            (() => {
              if (window.Rustite) return;
              let seq = 0;
              const pending = new Map();
              window.RustiteBridge.onmessage = event => {
                if (typeof event.data !== 'string') return;
                let response;
                try { response = JSON.parse(event.data); } catch (_) { return; }
                const item = pending.get(response.requestId);
                if (!item) return;
                pending.delete(response.requestId);
                response.ok ? item.resolve(response.result) : item.reject(new Error(response.error?.code || 'request_failed'));
              };
              window.Rustite = Object.freeze({
                protocol: 'rustite.local.v1',
                request(service, params = {}) {
                  const requestId = 'html-' + (++seq) + '-' + Date.now();
                  return new Promise((resolve, reject) => {
                    pending.set(requestId, {resolve, reject});
                    window.RustiteBridge.postMessage(JSON.stringify({
                      protocol: 'rustite.local.v1', requestId, service, params
                    }));
                    setTimeout(() => {
                      const item = pending.get(requestId);
                      if (item) { pending.delete(requestId); item.reject(new Error('request_timeout')); }
                    }, 10000);
                  });
                }
              });
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun handleBridgeMessage(
        view: WebView,
        message: String,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy
    ) {
        if (!isMainFrame || sourceOrigin.scheme != "https" || sourceOrigin.host != ASSET_DOMAIN ||
            !isAllowedExtensionUrl(Uri.parse(view.url ?: ""))
        ) {
            replyProxy.postMessage(errorResponse("unknown", "origin_denied"))
            return
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            replyProxy.postMessage(errorResponse("unknown", "bridge_unavailable"))
            return
        }

        val parsed = RustiteLocalApiProtocol.parse(message)
        if (parsed.isFailure) {
            replyProxy.postMessage(errorResponse("unknown", "invalid_request"))
            return
        }
        val request = parsed.getOrThrow()
        if (request.service !in setOf("component.list", "browser.open", "clipboard.write")) {
            replyProxy.postMessage(errorResponse(request.requestId, "permission_denied"))
            return
        }

        val token = sessionToken
        if (token != null && RustiteLocalApiRuntime.sessions.authorize(token, componentId, request.service) != null) {
            val response = RustiteLocalApiRuntime.broker.dispatch(componentId, token, message)
            replyProxy.postMessage(response.toString())
        } else if (!consentPending) {
            consentPending = true
            AlertDialog.Builder(this)
                .setTitle("Rustite extension permission")
                .setMessage(
                    when (request.service) {
                        "component.list" -> "$componentId requests permission to view installed Rustite components. This access is limited to this launch."
                        "browser.open" -> "$componentId requests permission to open an HTTP or HTTPS URL in Rustite. This access is limited to this launch."
                        else -> "$componentId requests permission to place text generated by this extension on your clipboard. This access is limited to this launch."
                    }
                )
                .setNegativeButton("Deny") { _, _ ->
                    consentPending = false
                    replyProxy.postMessage(errorResponse(request.requestId, "permission_denied"))
                }
                .setPositiveButton("Allow once") { _, _ ->
                    consentPending = false
                    grantedCapabilities.add(request.service)
                    sessionToken?.let(RustiteLocalApiRuntime.sessions::revoke)
                    sessionToken = RustiteLocalApiRuntime.sessions.issue(
                        componentId,
                        grantedCapabilities.toSet()
                    )
                    val response = RustiteLocalApiRuntime.broker.dispatch(
                        componentId, sessionToken!!, message
                    )
                    replyProxy.postMessage(response.toString())
                }
                .setOnCancelListener {
                    consentPending = false
                    replyProxy.postMessage(errorResponse(request.requestId, "permission_denied"))
                }
                .show()
        } else {
            replyProxy.postMessage(errorResponse(request.requestId, "approval_pending"))
        }
    }

    private fun errorResponse(requestId: String, code: String): String =
        RustiteLocalApiProtocol.error(requestId, code, "Rustite did not approve this request").toString()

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
        sessionToken?.let { RustiteLocalApiRuntime.sessions.revoke(it) }
        sessionToken = null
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
        private const val BRIDGE_OBJECT = "RustiteBridge"
        private val COMPONENT_ID = Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$")
    }
}
