package dev.rustite

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.View
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/**
 * Engine boundary for Rustite's browser shell.
 *
 * The shell owns tabs, address-bar UI, bookmarks, history, privacy controls and
 * persistence. This class owns only the GeckoView surface and its GeckoSession.
 * Keeping those responsibilities separate lets the shell migrate without
 * replacing its existing data stores or Firebase account implementation.
 */
interface RustiteBrowserEngine {
    val view: View
    val currentUrl: String?
    val canGoBack: Boolean
    val canGoForward: Boolean

    fun open()
    fun loadUrl(url: String)
    fun goBack()
    fun goForward()
    fun reload()
    fun stop()
    fun setActive(active: Boolean)
    fun saveState(outState: Bundle, key: String)
    fun restoreState(savedState: Bundle, key: String): Boolean
    fun close()
}

/** GeckoView implementation of the Rustite browser-engine boundary. */
class GeckoBrowserEngine(
    context: Context,
    private val callbacks: Callbacks = Callbacks(),
    settings: Settings = Settings()
) : RustiteBrowserEngine {

    data class Settings(
        val javaScriptEnabled: Boolean = true,
        val trackingProtectionEnabled: Boolean = true,
        val privateMode: Boolean = false
    )

    data class Callbacks(
        val onNavigationStarted: (String) -> Unit = {},
        val onPageFinished: (Boolean) -> Unit = {},
        val onProgressChanged: (Int) -> Unit = {},
        val onLocationChanged: (String) -> Unit = {},
        val onTitleChanged: (String) -> Unit = {},
        val onHistoryChanged: (Boolean, Boolean) -> Unit = { _, _ -> },
        val onSessionStateChanged: () -> Unit = {},
        val onContentCrash: () -> Unit = {},
        /** Called for a user-initiated target=_blank/window.open request. The shell owns tab creation. */
        val onPopupRequested: (url: String, hasUserGesture: Boolean) -> Unit = { _, _ -> },
        /** Called for non-web schemes. The shell must apply an explicit protocol allowlist. */
        val onExternalProtocolRequested: (url: String, hasUserGesture: Boolean) -> Unit = { _, _ -> },
        val onBlockedExternalProtocol: (String) -> Unit = {}
    )

    private val appContext = context.applicationContext
    private val geckoView = GeckoView(context)
    private val session = GeckoSession(
        GeckoSessionSettings.Builder()
            .allowJavascript(settings.javaScriptEnabled)
            .useTrackingProtection(settings.trackingProtectionEnabled)
            .usePrivateMode(settings.privateMode)
            .build()
    )
    private var opened = false
    private var closed = false
    private var lastUrl: String? = null
    private var sessionState: GeckoSession.SessionState? = null

    override val view: View
        get() = geckoView

    override val currentUrl: String?
        get() = lastUrl

    private var backAvailable = false
    private var forwardAvailable = false

    override val canGoBack: Boolean
        get() = backAvailable

    override val canGoForward: Boolean
        get() = forwardAvailable

    init {
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                val uri = Uri.parse(request.uri)
                val scheme = uri.scheme?.lowercase()
                if (scheme == "http" || scheme == "https" ||
                    (scheme == "about" && request.uri == "about:blank")) {
                    if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                        // GeckoView asks the host to create a separate session for popups.
                        // Rustite owns that session through its existing tab model, so hand
                        // the URL to the shell and cancel this session's default handling.
                        if (request.hasUserGesture) {
                            callbacks.onPopupRequested(request.uri, true)
                        }
                        return GeckoResult.deny()
                    }
                    return GeckoResult.allow()
                }

                // Never launch an external app from an arbitrary page or redirect.
                // Only surface user-initiated requests to the shell; the shell must
                // apply its allowlist and provider-compatible authentication policy.
                if (request.hasUserGesture) {
                    callbacks.onExternalProtocolRequested(request.uri, true)
                } else {
                    callbacks.onBlockedExternalProtocol(request.uri)
                }
                return GeckoResult.deny()
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank()) {
                    val changed = lastUrl != url
                    lastUrl = url
                    if (changed) callbacks.onLocationChanged(url)
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                backAvailable = canGoBack
                callbacks.onHistoryChanged(backAvailable, forwardAvailable)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                forwardAvailable = canGoForward
                callbacks.onHistoryChanged(backAvailable, forwardAvailable)
            }
        })

        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                lastUrl = url
                callbacks.onNavigationStarted(url)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                callbacks.onPageFinished(success)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                callbacks.onProgressChanged(progress)
            }

            override fun onSessionStateChange(
                session: GeckoSession,
                sessionState: GeckoSession.SessionState
            ) {
                this@GeckoBrowserEngine.sessionState = sessionState
                callbacks.onSessionStateChanged()
            }
        })

        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                callbacks.onTitleChanged(title.orEmpty())
            }

            override fun onCrash(session: GeckoSession) {
                callbacks.onContentCrash()
            }
        })
    }

    override fun open() {
        check(!closed) { "Cannot open a closed GeckoBrowserEngine" }
        if (opened) return
        session.open(runtime())
        geckoView.setSession(session)
        session.setActive(true)
        opened = true
    }

    override fun loadUrl(url: String) {
        ensureOpen()
        callbacks.onNavigationStarted(url)
        session.loadUri(url)
    }

    override fun goBack() {
        if (opened && backAvailable) session.goBack()
    }

    override fun goForward() {
        if (opened && forwardAvailable) session.goForward()
    }

    override fun reload() {
        if (opened) session.reload()
    }

    override fun stop() {
        if (opened) session.stop()
    }

    override fun setActive(active: Boolean) {
        if (opened && !closed) session.setActive(active)
    }

    override fun saveState(outState: Bundle, key: String) {
        sessionState?.let { outState.putParcelable(key, it) }
    }

    @Suppress("DEPRECATION")
    override fun restoreState(savedState: Bundle, key: String): Boolean {
        val restored = savedState.getParcelable<GeckoSession.SessionState>(key) ?: return false
        ensureOpen()
        session.restoreState(restored)
        sessionState = restored
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        if (opened) {
            session.setActive(false)
            geckoView.releaseSession()
            session.close()
        }
        opened = false
    }

    private fun ensureOpen() {
        if (!opened) open()
    }

    private fun runtime(): GeckoRuntime = sharedRuntime
        ?: GeckoRuntime.create(appContext).also { sharedRuntime = it }

    companion object {
        const val STATE_KEY = "rustite.gecko.session_state"

        @Volatile
        private var sharedRuntime: GeckoRuntime? = null
    }
}
