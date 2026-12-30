package dev.rustite

import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.HandlerThread
import android.util.Log
import android.view.View
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.WebExtension
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val settings: Settings = Settings()
) : RustiteBrowserEngine {

    data class Settings(
        val javaScriptEnabled: Boolean = true,
        val trackingProtectionEnabled: Boolean = true,
        val privateMode: Boolean = false,
        val imagesEnabled: Boolean = true,
        val blockThirdPartyCookies: Boolean = true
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
        val onPopupSessionCreated: (parent: GeckoSession, child: GeckoSession, url: String) -> Unit = { _, _, _ -> },
        /** Called for non-web schemes. The shell must apply an explicit protocol allowlist. */
        val onExternalProtocolRequested: (url: String, hasUserGesture: Boolean) -> Unit = { _, _ -> },
        val onBlockedExternalProtocol: (String) -> Unit = {},
        val onLoadError: (String, String) -> Unit = { _, _ -> },
        val onDownloadRequested: (String, String?, String?, Long) -> Unit = { _, _, _, _ -> },
        /** Launches GeckoView's Android FIDO/WebAuthn activity and returns its result. */
        val onStartActivityForResult: (PendingIntent) -> GeckoResult<Intent>? = { null }
    )

    private val appContext = context.applicationContext
    private val preferenceThread = HandlerThread("Rustite-GeckoPreferences").apply { start() }
    private val preferenceHandler = Handler(preferenceThread.looper)
    private val callbackHandler = Handler(Looper.getMainLooper())
    private val geckoView = GeckoView(context)
    private var session = GeckoSession(
        GeckoSessionSettings.Builder()
            .allowJavascript(settings.javaScriptEnabled)
            .useTrackingProtection(settings.trackingProtectionEnabled)
            .usePrivateMode(settings.privateMode)
            .build()
    )
    private val managedSessions = ConcurrentHashMap.newKeySet<GeckoSession>()
    private val sessionUrls = ConcurrentHashMap<GeckoSession, String>()
    private val sessionBackStates = ConcurrentHashMap<GeckoSession, Boolean>()
    private val sessionForwardStates = ConcurrentHashMap<GeckoSession, Boolean>()
    private val sessionJavaScriptStates = ConcurrentHashMap<GeckoSession, Boolean>()
    private val sessionTrackingProtectionStates = ConcurrentHashMap<GeckoSession, Boolean>()
    private var defaultJavaScriptEnabled = settings.javaScriptEnabled
    private var defaultTrackingProtectionEnabled = settings.trackingProtectionEnabled
    private var imagesEnabled = settings.imagesEnabled
    private var thirdPartyCookiesBlocked = settings.blockThirdPartyCookies
    private var desktopModeEnabled = false
    private var userAgentOverride: String? = null
    private var opened = false
    private var closed = false
    private var lastUrl: String? = null
    private var virtualUrl: String? = null
    private var hasLoadedRustiteHome = false
    private var lastDataContent: String? = null
    private var lastDataMimeType: String = "text/html"
    private var lastDataDisplayUrl: String? = null
    private var sessionState: GeckoSession.SessionState? = null
    private var bridgePort: WebExtension.Port? = null
    private var bridgeReady = false
    private var bridgeExtension: WebExtension? = null
    private var protectionExtensionReady = false
    private val deferredNavigation = mutableListOf<() -> Unit>()
    private val bridgePorts = ConcurrentHashMap<GeckoSession, WebExtension.Port>()
    private var allowRustiteDataLoad = false
    private var pendingNavigation: (() -> Unit)? = null
    private var pendingRestoreState: GeckoSession.SessionState? = null
    private var recoveringFromCrash = false
    private var activityDelegate: GeckoRuntime.ActivityDelegate? = null
    private val pendingJavaScript = ConcurrentHashMap<String, (String?) -> Unit>()
    private val pendingJavaScriptSessions = ConcurrentHashMap<String, GeckoSession>()
    private val pendingJavaScriptTimeouts = ConcurrentHashMap<String, Runnable>()
    private val pendingBridgeMessages = ConcurrentHashMap<GeckoSession, ConcurrentHashMap<String, JSONObject>>()

    override val view: View
        get() = geckoView

    override val currentUrl: String?
        get() = virtualUrl ?: sessionUrls[session] ?: lastUrl

    val currentSession: GeckoSession
        get() = session

    val isJavaScriptEnabled: Boolean
        get() = sessionJavaScriptStates[session] ?: defaultJavaScriptEnabled
    val isTrackingProtectionEnabled: Boolean
        get() = sessionTrackingProtectionStates[session] ?: defaultTrackingProtectionEnabled
    val areImagesEnabled: Boolean
        get() = imagesEnabled
    val areThirdPartyCookiesBlocked: Boolean
        get() = thirdPartyCookiesBlocked
    val isDesktopModeEnabled: Boolean
        get() = desktopModeEnabled
    val currentUserAgentOverride: String?
        get() = userAgentOverride

    private var backAvailable = false
    private var forwardAvailable = false

    override val canGoBack: Boolean
        get() = backAvailable

    override val canGoForward: Boolean
        get() = forwardAvailable

    init {
        managedSessions.add(session)
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                val uri = Uri.parse(request.uri)
                val scheme = uri.scheme?.lowercase()
                if (scheme == "data" && allowRustiteDataLoad) {
                    allowRustiteDataLoad = false
                    return GeckoResult.allow()
                }
                if (scheme == "http" || scheme == "https" ||
                    (scheme == "about" && request.uri == "about:blank")) {
                    // Ordinary pages and provider sign-in pages both stay in GeckoView.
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

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession>? {
                val scheme = Uri.parse(uri).scheme?.lowercase()
                val allowedWindow = scheme == "http" || scheme == "https" || uri == "about:blank"
                if (!allowedWindow) {
                    Log.w(TAG, "Blocked new-window request with unsupported scheme=${scheme ?: "(none)"}")
                    callbacks.onBlockedExternalProtocol(uri)
                    return null
                }

                // GeckoView opens the returned session itself. It must still be unopened
                // here; attaching it to the view does not call open().
                val child = createSessionForTab(session, inheritSettings = true)
                managedSessions.add(child)
                sessionUrls[child] = uri
                val displayedSession = this@GeckoBrowserEngine.session
                try { displayedSession.setActive(false) } catch (_: Exception) { }
                if (session !== displayedSession) {
                    try { session.setActive(false) } catch (_: Exception) { }
                }
                this@GeckoBrowserEngine.session = child
                geckoView.setSession(child)
                child.setActive(true)
                callbacks.onPopupSessionCreated(session, child, uri)
                Log.i(TAG, "Created Gecko child session for new window (scheme=$scheme)")
                return GeckoResult.fromValue(child)
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank()) {
                    val reportedUrl = if (url.startsWith("data:") && hasLoadedRustiteHome) lastDataDisplayUrl ?: url else url
                    sessionUrls[session] = reportedUrl
                    if (session === this@GeckoBrowserEngine.session) {
                        virtualUrl = reportedUrl.takeIf { url.startsWith("data:") }
                        lastUrl = reportedUrl
                        callbacks.onLocationChanged(reportedUrl)
                    }
                }
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: org.mozilla.geckoview.WebRequestError
            ): GeckoResult<String>? {
                // Error messages can contain request details. Keep diagnostics to stable
                // engine codes and a URL with query/fragment data removed.
                val detail = "Gecko error code=${error.code}, category=${error.category}"
                val safeUrl = RustiteLogSanitizer.sanitizeUrl(uri.orEmpty())
                if (session === this@GeckoBrowserEngine.session) {
                    Log.e(TAG, "Page load failed for $safeUrl: $detail")
                    diagnoseNetworkPath(uri)
                    callbacks.onLoadError(safeUrl, detail)
                } else {
                    Log.w(TAG, "Inactive tab navigation failed for $safeUrl: $detail")
                }
                return null
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                sessionBackStates[session] = canGoBack
                if (session === this@GeckoBrowserEngine.session) {
                    backAvailable = canGoBack
                    callbacks.onHistoryChanged(backAvailable, forwardAvailable)
                }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                sessionForwardStates[session] = canGoForward
                if (session === this@GeckoBrowserEngine.session) {
                    forwardAvailable = canGoForward
                    callbacks.onHistoryChanged(backAvailable, forwardAvailable)
                }
            }
        })

        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                val reportedUrl = if (url.startsWith("data:") && hasLoadedRustiteHome) lastDataDisplayUrl ?: url else url
                sessionUrls[session] = reportedUrl
                if (session === this@GeckoBrowserEngine.session) {
                    virtualUrl = reportedUrl.takeIf { url.startsWith("data:") }
                    lastUrl = reportedUrl
                    callbacks.onNavigationStarted(reportedUrl)
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (session === this@GeckoBrowserEngine.session) callbacks.onPageFinished(success)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                if (session === this@GeckoBrowserEngine.session) callbacks.onProgressChanged(progress)
            }

            override fun onSessionStateChange(
                session: GeckoSession,
                sessionState: GeckoSession.SessionState
            ) {
                if (session === this@GeckoBrowserEngine.session) {
                    this@GeckoBrowserEngine.sessionState = sessionState
                    callbacks.onSessionStateChanged()
                }
            }
        })

        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (session === this@GeckoBrowserEngine.session) callbacks.onTitleChanged(title.orEmpty())
            }

            override fun onCrash(session: GeckoSession) {
                if (session === this@GeckoBrowserEngine.session) {
                    Log.e(TAG, "Active Gecko content process crashed; url=${RustiteLogSanitizer.sanitizeUrl(currentUrl ?: "(unknown)")}")
                    callbacks.onContentCrash()
                    recoverAfterContentCrash()
                } else {
                    Log.w(TAG, "Inactive Gecko tab content process crashed")
                }
            }

            override fun onKill(session: GeckoSession) {
                if (session === this@GeckoBrowserEngine.session) {
                    Log.e(TAG, "Active Gecko content process was killed; url=${RustiteLogSanitizer.sanitizeUrl(currentUrl ?: "(unknown)")}")
                    callbacks.onContentCrash()
                    recoverAfterContentCrash()
                } else {
                    Log.w(TAG, "Inactive Gecko tab content process was killed")
                }
            }

            override fun onExternalResponse(
                session: GeckoSession,
                response: org.mozilla.geckoview.WebResponse
            ) {
                val headers = response.headers
                val mimeType = headers["content-type"]?.substringBefore(";")
                val disposition = headers["content-disposition"]
                val length = headers["content-length"]?.toLongOrNull() ?: -1L
                callbacks.onDownloadRequested(response.uri, mimeType, disposition, length)
                response.body?.close()
            }
        })
    }

    override fun open() {
        check(!closed) { "Cannot open a closed GeckoBrowserEngine" }
        if (opened) return
        val geckoRuntime = runtime()
        val delegate = object : GeckoRuntime.ActivityDelegate {
            override fun onStartActivityForResult(intent: PendingIntent): GeckoResult<Intent>? {
                Log.i(
                    TAG,
                    "GeckoRuntime requested Android WebAuthn activity; creatorPackage=${intent.creatorPackage}, " +
                        "creatorUid=${intent.creatorUid}"
                )
                return callbacks.onStartActivityForResult(intent)
            }
        }
        activityDelegate = delegate
        geckoRuntime.setActivityDelegate(delegate)
        Log.i(TAG, "Installed GeckoRuntime ActivityDelegate for Android WebAuthn handoff")
        session.open(geckoRuntime)
        managedSessions.add(session)
        sessionJavaScriptStates[session] = defaultJavaScriptEnabled
        sessionTrackingProtectionStates[session] = defaultTrackingProtectionEnabled
        geckoView.setSession(session)
        session.setActive(true)
        opened = true
        setImagesEnabled(settings.imagesEnabled)
        setThirdPartyCookiesBlocked(settings.blockThirdPartyCookies)

        // Install the bundled protection and page-tools extension before the first
        // navigation so the initial document cannot race past request filtering.
        geckoRuntime.webExtensionController
            .ensureBuiltIn(BRIDGE_EXTENSION_URI, BRIDGE_EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension == null) {
                        Log.e(TAG, "Rustite Gecko bridge installation returned no extension")
                        finishProtectionExtensionSetup()
                        return@accept
                    }
                    bridgeExtension = extension
                    managedSessions.forEach { tab -> installBridgeForSession(tab, extension) }
                    bridgeReady = bridgePorts[session] != null
                    finishProtectionExtensionSetup()
                },
                { error ->
                    Log.e(TAG, "Unable to install Rustite Gecko bridge; Gecko's built-in protection remains available", error)
                    finishProtectionExtensionSetup()
                }
            )
    }

    private fun finishProtectionExtensionSetup() {
        if (closed) {
            deferredNavigation.clear()
            pendingNavigation = null
            pendingRestoreState = null
            return
        }
        protectionExtensionReady = true
        val restore = pendingRestoreState
        if (restore != null) {
            pendingRestoreState = null
            pendingNavigation = null
            session.restoreState(restore)
        } else {
            val navigation = pendingNavigation
            pendingNavigation = null
            navigation?.invoke()
        }
        val queued = deferredNavigation.toList()
        deferredNavigation.clear()
        queued.forEach { action ->
            try { action() } catch (error: Exception) {
                Log.w(TAG, "Deferred Gecko navigation failed", error)
            }
        }
    }

    private fun runAfterProtectionSetup(action: () -> Unit) {
        if (protectionExtensionReady) action() else deferredNavigation.add(action)
    }

    private fun installBridgeForSession(target: GeckoSession, extension: WebExtension) {
        target.webExtensionController.setMessageDelegate(
            extension,
            object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    bridgePorts[target] = port
                    if (target === session) {
                        bridgePort = port
                        bridgeReady = true
                    }
                    pendingBridgeMessages.remove(target)?.values?.forEach { message ->
                        val id = message.optString("id")
                        // A queued callback request may have timed out while the extension
                        // was starting. Never execute an already-expired page script.
                        if (message.optBoolean("expectsResult") && !pendingJavaScript.containsKey(id)) {
                            return@forEach
                        }
                        try {
                            port.postMessage(message)
                        } catch (error: Exception) {
                            completePendingJavaScript(id, null)
                            Log.w(TAG, "Could not flush queued page-tool message to its tab", error)
                        }
                    }
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, port: WebExtension.Port) {
                            val payload = message as? JSONObject ?: return
                            val id = payload.optString("id")
                            if (id.isBlank()) return
                            completePendingJavaScript(
                                id,
                                payload.optString("result").takeIf { payload.has("result") && !payload.has("error") }
                            )
                        }

                        override fun onDisconnect(port: WebExtension.Port) {
                            if (bridgePorts[target] === port) bridgePorts.remove(target)
                            if (target === session && bridgePort === port) {
                                bridgePort = null
                                bridgeReady = false
                            }
                            pendingJavaScriptSessions.entries
                                .filter { it.value === target }
                                .map { it.key }
                                .forEach { id -> completePendingJavaScript(id, null) }
                        }
                    })
                }
            },
            BRIDGE_NATIVE_APP
        )
    }

    fun attachSession(target: GeckoSession, fallbackUrl: String? = null) {
        if (closed || target === session) return
        try { session.setActive(false) } catch (_: Exception) { }
        session = target
        geckoView.setSession(target)
        target.setActive(true)
        virtualUrl = null
        lastUrl = sessionUrls[target] ?: fallbackUrl ?: lastUrl
        bridgePort = bridgePorts[target]
        bridgeReady = bridgePort != null
        backAvailable = sessionBackStates[target] ?: false
        forwardAvailable = sessionForwardStates[target] ?: false
        callbacks.onHistoryChanged(backAvailable, forwardAvailable)
    }

    fun createTabSession(): GeckoSession {
        val created = createSessionForTab(session, inheritSettings = false)
        managedSessions.add(created)
        created.open(runtime())
        attachSession(created)
        return created
    }

    fun closeTabSession(target: GeckoSession) {
        if (target === session) return
        if (managedSessions.remove(target)) {
            sessionUrls.remove(target)
            sessionBackStates.remove(target)
            sessionForwardStates.remove(target)
            sessionJavaScriptStates.remove(target)
            sessionTrackingProtectionStates.remove(target)
            bridgePorts.remove(target)
            pendingBridgeMessages.remove(target)?.keys?.forEach { id -> completePendingJavaScript(id, null) }
            pendingJavaScriptSessions.entries
                .filter { it.value === target }
                .map { it.key }
                .forEach { id -> completePendingJavaScript(id, null) }
            try { target.setActive(false) } catch (_: Exception) { }
            try { target.close() } catch (error: Exception) {
                Log.w(TAG, "Could not close inactive tab session", error)
            }
        }
    }

    private fun createSessionForTab(source: GeckoSession, inheritSettings: Boolean): GeckoSession {
        val javascript = if (inheritSettings) {
            sessionJavaScriptStates[source] ?: defaultJavaScriptEnabled
        } else defaultJavaScriptEnabled
        val trackingProtection = if (inheritSettings) {
            sessionTrackingProtectionStates[source] ?: defaultTrackingProtectionEnabled
        } else defaultTrackingProtectionEnabled
        val created = GeckoSession(
            GeckoSessionSettings.Builder()
                .allowJavascript(javascript)
                .useTrackingProtection(trackingProtection)
                .usePrivateMode(settings.privateMode)
                .build()
        )
        sessionJavaScriptStates[created] = javascript
        sessionTrackingProtectionStates[created] = trackingProtection
        created.setNavigationDelegate(source.navigationDelegate)
        created.setProgressDelegate(source.progressDelegate)
        created.setContentDelegate(source.contentDelegate)
        bridgeExtension?.let { installBridgeForSession(created, it) }
        created.settings.setUserAgentMode(
            if (desktopModeEnabled) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        )
        created.settings.setViewportMode(
            if (desktopModeEnabled) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        )
        userAgentOverride?.let { created.settings.setUserAgentOverride(it) }
        return created
    }

    override fun loadUrl(url: String) {
        ensureOpen()
        virtualUrl = null
        lastUrl = url
        sessionUrls[session] = url
        callbacks.onNavigationStarted(url)
        val targetSession = session
        runAfterProtectionSetup {
            if (!closed && targetSession.isOpen) targetSession.loadUri(url)
        }
    }

    /**
     * Evaluate Rustite-owned DOM tooling through the session's built-in
     * WebExtension. This preserves page-tool features without relying on
     * WebView's evaluateJavascript API, which GeckoView does not provide.
     */
    fun evaluateJavascript(script: String, callback: ((String?) -> Unit)? = null) {
        if (!opened || closed || script.length > MAX_PAGE_SCRIPT_CHARS ||
            (callback != null && pendingJavaScript.size >= MAX_PENDING_JAVASCRIPT_REQUESTS)) {
            callback?.invoke(null)
            return
        }
        val id = UUID.randomUUID().toString()
        if (callback != null) {
            pendingJavaScript[id] = callback
            pendingJavaScriptSessions[id] = session
            val timeout = Runnable { completePendingJavaScript(id, null) }
            pendingJavaScriptTimeouts[id] = timeout
            callbackHandler.postDelayed(timeout, PENDING_JAVASCRIPT_TIMEOUT_MS)
        }
        val message = JSONObject()
            .put("type", "evaluate")
            .put("id", id)
            .put("expectsResult", callback != null)
            .put("code", script)
        val port = bridgePorts[session]
        if (port == null) {
            val queued = pendingBridgeMessages.computeIfAbsent(session) { ConcurrentHashMap() }
            if (queued.size >= MAX_PENDING_BRIDGE_MESSAGES) {
                completePendingJavaScript(id, null)
                return
            }
            queued[id] = message
            return
        }
        try {
            port.postMessage(message)
        } catch (error: Exception) {
            completePendingJavaScript(id, null)
            Log.w(TAG, "Could not dispatch page script through Gecko bridge", error)
        }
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

    fun loadData(data: String, mimeType: String = "text/html", displayUrl: String? = null) {
        ensureOpen()
        virtualUrl = displayUrl
        if (!displayUrl.isNullOrBlank()) sessionUrls[session] = displayUrl
        hasLoadedRustiteHome = !displayUrl.isNullOrBlank()
        lastDataContent = data
        lastDataMimeType = mimeType
        lastDataDisplayUrl = displayUrl
        if (!displayUrl.isNullOrBlank()) {
            lastUrl = displayUrl
            callbacks.onNavigationStarted(displayUrl)
        }
        allowRustiteDataLoad = true
        val baseTag = displayUrl?.let { base ->
            "<base href=\"" + base.replace("&", "&amp;").replace("\"", "&quot;") + "\">"
        }.orEmpty()
        val html = if (mimeType.startsWith("text/html", ignoreCase = true) && baseTag.isNotEmpty()) {
            val headPattern = Regex("(?i)<head\\b[^>]*>")
            val headMatch = headPattern.find(data)
            if (headMatch != null) {
                data.replaceRange(headMatch.range, headMatch.value + baseTag)
            } else {
                "<head>" + baseTag + "</head>" + data
            }
        } else data
        // Loader.data creates a top-level data: URI. Explicitly allow this app-owned
        // document and preserve WebView loadDataWithBaseURL semantics with a base tag.
        val targetSession = session
        runAfterProtectionSetup {
            if (!closed && targetSession.isOpen) {
                targetSession.load(
                    GeckoSession.Loader()
                        .data(html, mimeType)
                        .flags(GeckoSession.LOAD_FLAGS_FORCE_ALLOW_DATA_URI)
                )
            }
        }
    }

    fun setJavaScriptEnabled(enabled: Boolean) {
        sessionJavaScriptStates[session] = enabled
        if (opened && session.isOpen) session.settings.setAllowJavascript(enabled)
    }

    fun setJavaScriptEnabledForAllTabs(enabled: Boolean) {
        defaultJavaScriptEnabled = enabled
        managedSessions.forEach { tab ->
            sessionJavaScriptStates[tab] = enabled
            if (tab.isOpen) tab.settings.setAllowJavascript(enabled)
        }
    }

    fun setTrackingProtectionEnabled(enabled: Boolean) {
        sessionTrackingProtectionStates[session] = enabled
        if (opened && session.isOpen) session.settings.setUseTrackingProtection(enabled)
    }

    fun setTrackingProtectionEnabledForAllTabs(enabled: Boolean) {
        defaultTrackingProtectionEnabled = enabled
        managedSessions.forEach { tab ->
            sessionTrackingProtectionStates[tab] = enabled
            if (tab.isOpen) tab.settings.setUseTrackingProtection(enabled)
        }
    }

    @OptIn(markerClass = [ExperimentalGeckoViewApi::class])
    fun setImagesEnabled(enabled: Boolean) {
        imagesEnabled = enabled
        preferenceHandler.post {
            GeckoPreferenceController.setGeckoPref(
                "permissions.default.image",
                if (enabled) 1 else 2,
                GeckoPreferenceController.PREF_BRANCH_USER
            ).accept(
                { },
                { error -> Log.w(TAG, "Could not update Gecko image policy", error) }
            )
        }
    }

    @OptIn(markerClass = [ExperimentalGeckoViewApi::class])
    fun setThirdPartyCookiesBlocked(blocked: Boolean) {
        thirdPartyCookiesBlocked = blocked
        preferenceHandler.post {
            GeckoPreferenceController.setGeckoPref(
                "network.cookie.cookieBehavior",
                if (blocked) 1 else 0,
                GeckoPreferenceController.PREF_BRANCH_USER
            ).accept(
                { },
                { error -> Log.w(TAG, "Could not update Gecko cookie policy", error) }
            )
        }
    }

    fun setDesktopMode(enabled: Boolean) {
        desktopModeEnabled = enabled
        managedSessions.forEach { tab ->
            if (tab.isOpen) {
                tab.settings.setUserAgentMode(
                    if (enabled) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                    else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                )
                tab.settings.setViewportMode(
                    if (enabled) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                    else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
                )
            }
        }
    }

    fun setUserAgentOverride(value: String?) {
        userAgentOverride = value
        managedSessions.forEach { tab ->
            if (tab.isOpen) tab.settings.setUserAgentOverride(value)
        }
    }

    fun findInPage(query: String?, backwards: Boolean = false) {
        if (!opened) return
        val flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else 0
        session.finder.find(query, flags)
    }

    fun clearFindInPage() {
        if (opened) session.finder.clear()
    }

    fun clearCache(callback: ((Boolean) -> Unit)? = null) {
        runtime().storageController.clearData(
            org.mozilla.geckoview.StorageController.ClearFlags.ALL_CACHES
        ).accept(
            { callback?.invoke(true) },
            { error ->
                Log.w(TAG, "Gecko cache clear failed", error)
                callback?.invoke(false)
            }
        )
    }

    fun clearCookies(callback: ((Boolean) -> Unit)? = null) {
        runtime().storageController.clearData(
            org.mozilla.geckoview.StorageController.ClearFlags.COOKIES
        ).accept(
            { callback?.invoke(true) },
            { error ->
                Log.w(TAG, "Gecko cookie clear failed", error)
                callback?.invoke(false)
            }
        )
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
        // Android may unparcel an old or partially written GeckoSession state after
        // process death. GeckoView's SessionState parcel reader can throw before
        // returning a value, so treat that snapshot as unavailable and let the
        // Rustite tab metadata restore the active URL instead of crashing startup.
        val restored = try {
            savedState.getParcelable<GeckoSession.SessionState>(key)
        } catch (error: Exception) {
            Log.w(TAG, "Ignoring an unreadable saved GeckoSession state; restoring from Rustite tab metadata", error)
            null
        } ?: return false
        ensureOpen()
        sessionState = restored
        if (protectionExtensionReady) {
            session.restoreState(restored)
        } else {
            pendingRestoreState = restored
        }
        return true
    }

    override fun close() {
        if (closed) return
        activityDelegate?.let { delegate ->
            if (sharedRuntime?.activityDelegate === delegate) {
                sharedRuntime?.setActivityDelegate(null)
            }
        }
        activityDelegate = null
        closed = true
        if (opened) {
            managedSessions.forEach { managed ->
                try { managed.setActive(false) } catch (_: Exception) { }
            }
            geckoView.releaseSession()
            managedSessions.toList().forEach { managed ->
                try { managed.close() } catch (error: Exception) {
                    Log.w(TAG, "Could not close Gecko tab session", error)
                }
            }
            managedSessions.clear()
            sessionUrls.clear()
            sessionBackStates.clear()
            sessionForwardStates.clear()
            sessionJavaScriptStates.clear()
            sessionTrackingProtectionStates.clear()
        }
        opened = false
        bridgePort = null
        bridgeReady = false
        bridgeExtension = null
        bridgePorts.clear()
        pendingNavigation = null
        pendingRestoreState = null
        deferredNavigation.clear()
        pendingBridgeMessages.clear()
        pendingJavaScript.keys.toList().forEach { id -> completePendingJavaScript(id, null) }
        pendingJavaScriptTimeouts.values.forEach { callbackHandler.removeCallbacks(it) }
        pendingJavaScriptTimeouts.clear()
        pendingJavaScript.clear()
        pendingJavaScriptSessions.clear()
        preferenceThread.quitSafely()
    }

    private fun completePendingJavaScript(id: String, result: String?) {
        pendingJavaScriptSessions.remove(id)?.let { target ->
            pendingBridgeMessages[target]?.remove(id)
        }
        pendingJavaScriptTimeouts.remove(id)?.let(callbackHandler::removeCallbacks)
        pendingJavaScript.remove(id)?.invoke(result)
    }

    private fun ensureOpen() {
        if (!opened) open()
    }

    private fun recoverAfterContentCrash() {
        if (closed || recoveringFromCrash) {
            Log.w(TAG, "Ignoring duplicate Gecko crash recovery request; closed=$closed recovering=$recoveringFromCrash")
            return
        }

        recoveringFromCrash = true
        val crashedSession = session
        val fallback = currentUrl
        Log.w(TAG, "Starting Gecko content recovery with a fresh session; restoreUrl=${RustiteLogSanitizer.sanitizeUrl(fallback ?: "(none)")}")

        try {
            // A crashed content session is replaced rather than reopened.
            val replacement = createSessionForTab(crashedSession, inheritSettings = true)
            managedSessions.add(replacement)
            if (!fallback.isNullOrBlank()) sessionUrls[replacement] = fallback

            session = replacement
            virtualUrl = null
            lastUrl = fallback ?: lastUrl
            backAvailable = false
            forwardAvailable = false
            sessionState = null

            bridgeReady = false
            bridgePort = null
            pendingJavaScript.keys.toList().forEach { id -> completePendingJavaScript(id, null) }
            pendingJavaScriptTimeouts.values.forEach { callbackHandler.removeCallbacks(it) }
            pendingJavaScriptTimeouts.clear()
            pendingJavaScript.clear()
            pendingJavaScriptSessions.clear()
            pendingBridgeMessages.clear()
            bridgePorts.remove(crashedSession)

            opened = false
            geckoView.releaseSession()
            try {
                crashedSession.setActive(false)
                crashedSession.close()
            } catch (error: Exception) {
                Log.w(TAG, "Could not close crashed Gecko session during recovery", error)
            }
            managedSessions.remove(crashedSession)
            sessionUrls.remove(crashedSession)
            sessionBackStates.remove(crashedSession)
            sessionForwardStates.remove(crashedSession)
            sessionJavaScriptStates.remove(crashedSession)
            sessionTrackingProtectionStates.remove(crashedSession)

            pendingNavigation = {
                if (fallback == lastDataDisplayUrl && !lastDataContent.isNullOrBlank()) {
                    allowRustiteDataLoad = true
                    session.load(
                        GeckoSession.Loader()
                            .data(lastDataContent!!, lastDataMimeType)
                            .flags(GeckoSession.LOAD_FLAGS_FORCE_ALLOW_DATA_URI)
                    )
                } else if (!fallback.isNullOrBlank()) {
                    session.loadUri(fallback)
                }
            }
            open()
            Log.i(TAG, "Fresh Gecko session opened; queued recovery navigation=${RustiteLogSanitizer.sanitizeUrl(fallback ?: "(none)")}")
        } catch (error: Exception) {
            Log.e(TAG, "Could not recover Gecko content process; restoreUrl=${RustiteLogSanitizer.sanitizeUrl(fallback ?: "(none)")} (error=${error.javaClass.simpleName})")
        } finally {
            recoveringFromCrash = false
        }
    }

    private fun diagnoseNetworkPath(rawUrl: String?) {
        val uri = try { Uri.parse(rawUrl.orEmpty()) } catch (_: Exception) { return }
        val host = uri.host ?: return
        if (uri.scheme != "http" && uri.scheme != "https") return
        val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
        Thread({
            val cleartextAllowed = try {
                android.security.NetworkSecurityPolicy.getInstance()
                    .isCleartextTrafficPermitted(host)
            } catch (_: Exception) { false }
            val socket = java.net.Socket()
            try {
                socket.connect(java.net.InetSocketAddress(host, port), 3000)
                Log.i(TAG, "Network diagnostic after Gecko failure: TCP reachable to $host:$port; Android cleartextAllowed=$cleartextAllowed")
            } catch (error: Exception) {
                Log.w(TAG, "Network diagnostic after Gecko failure: TCP connection to $host:$port failed (${error.javaClass.simpleName}: ${error.message}); Android cleartextAllowed=$cleartextAllowed")
            } finally {
                try { socket.close() } catch (_: Exception) { }
            }
        }, "Rustite-Network-Diagnostic").start()
    }

    private fun runtime(): GeckoRuntime {
        sharedRuntime?.let { return it }
        return synchronized(GeckoBrowserEngine::class.java) {
            sharedRuntime ?: GeckoRuntime.create(appContext).also { created ->
                sharedRuntime = created
                // Warm the Gecko content process before the first user navigation.
                try {
                    created.warmUp()
                    Log.i(TAG, "GeckoRuntime warm-up requested")
                } catch (error: Exception) {
                    Log.w(TAG, "GeckoRuntime warm-up unavailable; continuing with normal startup", error)
                }
            }
        }
    }

    companion object {
        const val STATE_KEY = "rustite.gecko.session_state"
        private const val TAG = "RustiteGeckoEngine"
        private const val BRIDGE_EXTENSION_URI = "resource://android/assets/rustite_gecko_bridge/"
        private const val BRIDGE_EXTENSION_ID = "rustite-gecko-bridge@example.com"
        private const val BRIDGE_NATIVE_APP = "rustite"
        private const val MAX_PAGE_SCRIPT_CHARS = 65_536
        private const val MAX_PENDING_BRIDGE_MESSAGES = 64
        private const val MAX_PENDING_JAVASCRIPT_REQUESTS = 64
        private const val PENDING_JAVASCRIPT_TIMEOUT_MS = 30_000L

        @Volatile
        private var sharedRuntime: GeckoRuntime? = null
    }
}
