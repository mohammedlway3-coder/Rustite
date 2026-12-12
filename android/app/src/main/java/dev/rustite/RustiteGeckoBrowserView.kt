package dev.rustite

import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.app.AlertDialog
import org.mozilla.geckoview.GeckoSession

/**
 * GeckoView-backed browser surface used by Rustite's existing MainActivity.
 *
 * This deliberately presents a small shell-facing API rather than leaking
 * WebView types into the browser UI. The activity continues to own tabs,
 * bookmarks, history metadata, preferences and Firebase account state.
 */
class RustiteGeckoBrowserView(
    context: Context,
    settings: GeckoBrowserEngine.Settings,
    callbacks: GeckoBrowserEngine.Callbacks
) : FrameLayout(context) {
    val engine = GeckoBrowserEngine(context, callbacks, settings)
    val settings = SessionSettingsFacade(engine)
    val url: String? get() = engine.currentUrl
    val currentSession: GeckoSession get() = engine.currentSession
    val canGoBack: Boolean get() = engine.canGoBack
    val canGoForward: Boolean get() = engine.canGoForward

    init {
        engine.view.setBackgroundColor(android.graphics.Color.WHITE)
        addView(engine.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        engine.open()
    }

    fun loadUrl(url: String) = engine.loadUrl(url)
    fun setJavaScriptEnabledForAllTabs(enabled: Boolean) = engine.setJavaScriptEnabledForAllTabs(enabled)
    fun setTrackingProtectionEnabledForAllTabs(enabled: Boolean) = engine.setTrackingProtectionEnabledForAllTabs(enabled)
    fun attachSession(session: GeckoSession, fallbackUrl: String? = null) = engine.attachSession(session, fallbackUrl)
    fun createTabSession(): GeckoSession = engine.createTabSession()
    fun closeTabSession(session: GeckoSession) = engine.closeTabSession(session)
    fun reload() = engine.reload()
    fun stopLoading() = engine.stop()
    fun goBack() = engine.goBack()
    fun goForward() = engine.goForward()
    fun evaluateJavascript(script: String, callback: ((String?) -> Unit)? = null) =
        engine.evaluateJavascript(script, callback)

    fun loadDataWithBaseURL(
        baseUrl: String?,
        data: String,
        mimeType: String,
        encoding: String?,
        historyUrl: String?
    ) = engine.loadData(data, mimeType, baseUrl)

    fun saveState(outState: Bundle) =
        engine.saveState(outState, GeckoBrowserEngine.STATE_KEY)

    fun restoreState(savedState: Bundle): Any? =
        if (engine.restoreState(savedState, GeckoBrowserEngine.STATE_KEY)) this else null

    fun clearCache(includeDiskFiles: Boolean = true, callback: ((Boolean) -> Unit)? = null) =
        engine.clearCache(callback)

    fun clearCookies(callback: ((Boolean) -> Unit)? = null) =
        engine.clearCookies(callback)

    fun setBrowserTouchListener(listener: OnTouchListener?) {
        engine.view.setOnTouchListener(listener)
    }

    fun onPause() = engine.setActive(false)
    fun onResume() = engine.setActive(true)
    fun pauseTimers() = Unit // Gecko schedules inactive sessions at the engine level.
    fun resumeTimers() = Unit
    fun destroy() = engine.close()

    fun showFindDialog(initialText: String? = null, showIme: Boolean = true) {
        val input = EditText(context).apply {
            hint = "Find on page"
            setSingleLine(true)
            setText(initialText.orEmpty())
            setSelection(text.length)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("Find in page")
            .setView(content)
            .setPositiveButton("Find") { _, _ ->
                engine.findInPage(input.text.toString())
            }
            .setNeutralButton("Next") { _, _ ->
                engine.findInPage(null)
            }
            .setNegativeButton("Close") { _, _ -> engine.clearFindInPage() }
            .create()
        dialog.setOnShowListener {
            if (showIme) {
                input.requestFocus()
                input.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                        as? android.view.inputmethod.InputMethodManager
                    imm?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
        dialog.show()
    }

    class SessionSettingsFacade internal constructor(private val engine: GeckoBrowserEngine) {
        var javaScriptEnabled: Boolean
            get() = engine.isJavaScriptEnabled
            set(value) = engine.setJavaScriptEnabled(value)

        var loadsImagesAutomatically: Boolean
            get() = engine.areImagesEnabled
            set(value) = engine.setImagesEnabled(value)

        var trackingProtectionEnabled: Boolean
            get() = engine.isTrackingProtectionEnabled
            set(value) = engine.setTrackingProtectionEnabled(value)

        var thirdPartyCookiesBlocked: Boolean
            get() = engine.areThirdPartyCookiesBlocked
            set(value) = engine.setThirdPartyCookiesBlocked(value)

        var userAgentString: String?
            get() = engine.currentUserAgentOverride
            set(value) = engine.setUserAgentOverride(value)

        var desktopMode: Boolean
            get() = engine.isDesktopModeEnabled
            set(value) = engine.setDesktopMode(value)
    }
}
