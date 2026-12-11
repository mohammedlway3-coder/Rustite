package dev.rustite

import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.app.Activity
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Isolated first GeckoView spike. It deliberately does not replace MainActivity
 * or the existing WebView browser until the engine has been tested on-device.
 *
 * Web authentication navigation stays inside this GeckoSession. In particular,
 * this activity must not call RustiteAuthorizationTabs or launch Custom Tabs.
 */
class GeckoViewPrototypeActivity : Activity() {
    private lateinit var session: GeckoSession
    private lateinit var geckoView: GeckoView
    private lateinit var addressBar: EditText
    private lateinit var backButton: Button
    private lateinit var forwardButton: Button
    private var lastSessionState: GeckoSession.SessionState? = null
    private var lastKnownUrl: String = "https://example.com"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }

        val heading = TextView(this).apply {
            text = "Rustite • GeckoView experiment"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(heading)

        val abiLabel = TextView(this).apply {
            text = "Device ABI: ${RustiteAbiSelector.preferredAbi() ?: "unsupported"}"
            textSize = 12f
        }
        root.addView(abiLabel)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        backButton = button("‹") { if (::session.isInitialized) session.goBack() }.apply {
            isEnabled = false
        }
        forwardButton = button("›") { if (::session.isInitialized) session.goForward() }.apply {
            isEnabled = false
        }
        val reloadButton = button("↻") { if (::session.isInitialized) session.reload() }
        controls.addView(backButton)
        controls.addView(forwardButton)
        controls.addView(reloadButton)

        addressBar = EditText(this).apply {
            hint = "Search or enter address"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            textSize = 14f
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    loadAddress(text.toString())
                    true
                } else false
            }
        }
        controls.addView(addressBar, LinearLayout.LayoutParams(0, dp(48), 1f))
        controls.addView(button("Go") { loadAddress(addressBar.text.toString()) })
        root.addView(controls)

        geckoView = GeckoView(this)
        root.addView(
            geckoView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        setContentView(root)

        @Suppress("DEPRECATION")
        lastSessionState = savedInstanceState?.getParcelable(STATE_SESSION_STATE)

        session = GeckoSession()
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            /**
             * Keep normal web navigation, including OAuth redirects, in Gecko.
             * Popup requests are denied until a real tab/session switcher exists,
             * avoiding accidental replacement of the page the user is reading.
             */
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<org.mozilla.geckoview.AllowOrDeny>? {
                val scheme = Uri.parse(request.uri).scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                        // Do not replace the current page when a site requests a popup.
                        // A real tab model will handle new sessions in a later milestone.
                        return GeckoResult.deny()
                    }
                    return GeckoResult.allow()
                }
                // Experimental browser-only mode: do not hand off intent:, custom
                // app links, or other external protocols to Android. This prevents
                // an authentication page from silently opening another browser.
                // It can also block legitimate app-deep-link OAuth callbacks; those
                // need an explicit, trusted callback policy before being enabled.
                if (scheme == "about" && request.uri == "about:blank") {
                    return GeckoResult.allow()
                }
                return GeckoResult.deny()
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                runOnUiThread {
                    if (!url.isNullOrBlank()) {
                        lastKnownUrl = url
                    }
                    if (!url.isNullOrBlank() && !addressBar.hasFocus()) {
                        addressBar.setText(url)
                        addressBar.setSelection(addressBar.text.length)
                    }
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                runOnUiThread { backButton.isEnabled = canGoBack }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                runOnUiThread { forwardButton.isEnabled = canGoForward }
            }
        })
        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onSessionStateChange(
                session: GeckoSession,
                sessionState: GeckoSession.SessionState
            ) {
                lastSessionState = sessionState
            }
        })
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) {
                recoverFromContentCrash()
            }
        })

        session.open(runtime())
        geckoView.setSession(session)
        session.setActive(true)
        val incomingWebUrl = intent?.dataString?.takeIf { rawUrl ->
            val scheme = Uri.parse(rawUrl).scheme?.lowercase()
            scheme == "http" || scheme == "https"
        }
        if (lastSessionState != null) {
            session.restoreState(lastSessionState!!)
        } else {
            lastKnownUrl = incomingWebUrl ?: "https://example.com"
            session.loadUri(lastKnownUrl)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        lastSessionState?.let { outState.putParcelable(STATE_SESSION_STATE, it) }
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (::session.isInitialized && backButton.isEnabled) {
            session.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::session.isInitialized) session.setActive(true)
    }

    override fun onPause() {
        if (::session.isInitialized) session.setActive(false)
        super.onPause()
    }

    override fun onDestroy() {
        if (::session.isInitialized) {
            geckoView.releaseSession()
            session.close()
        }
        super.onDestroy()
    }

    private fun recoverFromContentCrash() {
        if (!::session.isInitialized || isFinishing || isDestroyed) return
        val stateToRestore = lastSessionState
        val fallbackUrl = lastKnownUrl
        geckoView.releaseSession()
        session.open(runtime())
        geckoView.setSession(session)
        session.setActive(true)
        if (stateToRestore != null) {
            session.restoreState(stateToRestore)
        } else {
            session.loadUri(fallbackUrl)
        }
    }

    private fun loadAddress(rawInput: String) {
        val input = rawInput.trim()
        if (input.isEmpty()) return
        val target = when {
            input.startsWith("https://", true) || input.startsWith("http://", true) -> input
            input.contains(' ') || !input.contains('.') ->
                "https://www.google.com/search?q=" + Uri.encode(input)
            else -> "https://$input"
        }
        addressBar.clearFocus()
        session.loadUri(target)
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun runtime(): GeckoRuntime = geckoRuntime ?: GeckoRuntime.create(this).also {
        geckoRuntime = it
    }

    companion object {
        private const val STATE_SESSION_STATE = "rustite.gecko.session_state"

        @Volatile
        private var geckoRuntime: GeckoRuntime? = null
    }
}
