package dev.rustite

import android.annotation.SuppressLint
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.app.DownloadManager
import android.app.PendingIntent
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.widget.Toast
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.animation.ObjectAnimator
import android.animation.AnimatorSet
import android.view.animation.DecelerateInterpolator
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.Collections
import java.util.ArrayDeque
import java.util.concurrent.CancellationException

/** Rustite Android browser with a dark, neon-accented gaming-browser aesthetic. */
class MainActivity : ComponentActivity() {
    private data class PendingWebAuthnLaunch(
        val pendingIntent: PendingIntent,
        val result: GeckoResult<Intent>
    )
    private val pendingWebAuthnLaunches = ArrayDeque<PendingWebAuthnLaunch>()
    private var activeWebAuthnResult: GeckoResult<Intent>? = null
    private val webAuthnActivityLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { activityResult ->
            val pending = activeWebAuthnResult
            activeWebAuthnResult = null
            if (pending != null) {
                val resultData = activityResult.data
                recordDevEvent(
                    "WebAuthn",
                    "Android passkey activity returned resultCode=${activityResult.resultCode}, dataPresent=${resultData != null}"
                )
                if (activityResult.resultCode == RESULT_OK && resultData != null) {
                    pending.complete(resultData)
                } else {
                    val failure = if (activityResult.resultCode == RESULT_OK) {
                        IllegalStateException("Android passkey activity returned no result data")
                    } else {
                        CancellationException("Android passkey activity returned resultCode=${activityResult.resultCode}")
                    }
                    recordDevLog("ERROR", "WebAuthn", failure.message ?: "Passkey activity did not return a result", failure)
                    pending.completeExceptionally(failure)
                }
            } else {
                recordDevLog("ERROR", "WebAuthn", "Android passkey activity returned without a pending Gecko request.", null)
            }
            launchNextWebAuthnActivity()
        }

    private lateinit var browser: RustiteGeckoBrowserView
    private lateinit var homeRenderer: android.webkit.WebView
    private lateinit var browserRoot: LinearLayout
    private val prefs by lazy { getSharedPreferences("rustite_settings", MODE_PRIVATE) }
    private val browserSessionPrefs by lazy { getSharedPreferences("rustite_browser_sessions", MODE_PRIVATE) }
    private lateinit var address: EditText
    private lateinit var bottomToolbar: LinearLayout
    private lateinit var tabScroll: ScrollView
    private lateinit var fullscreenButtonOverlay: Button
    private lateinit var progress: ProgressBar
    private lateinit var pageTitle: TextView
    private lateinit var tabRail: LinearLayout
    private lateinit var pageOverlay: LinearLayout
    private lateinit var loadingLabel: TextView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val browserSessionSaveRunnable = Runnable { persistBrowserSession(forceDisk = false) }
    private var loadingAnimator: AnimatorSet? = null
    private var pageLoadFailed = false
    private var detectedQrPayload: String? = null
    private var qrPageActionButton: Button? = null
    private var tripleTapCount = 0
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private val showLoadingOverlay = Runnable { if (!pageLoadFailed && ::pageOverlay.isInitialized) { pageOverlay.visibility = View.VISIBLE; startCraneAnimation() } }
    private val tabs = mutableListOf<TabState>()
    private var activeTab = 0
    private var tabsVisible = true
    private val selectedTabs = mutableSetOf<Int>()
    private var selectionMode = false
    private var tabActionPopup: android.widget.PopupWindow? = null
    private var updateReceiverRegistered = false
    private var settingsOnlyMode = false
    private var unlockedThisLaunch = false
    private var versionTapCount = 0
    private var versionTapReset = Handler(Looper.getMainLooper())
    private var accountStatusRefresh: (() -> Unit)? = null
    private var cloudSyncEnabled = false
    private val browserLockCurrentIterations = 600_000
    @Volatile private var browserPasswordVerificationInProgress = false
    private var pendingUpdateDownloadId = -1L
    private var pendingUpdateSha256: String? = null
    private fun restorePendingUpdateDownload() {
        val savedId = prefs.getLong("pending_update_download_id", -1L)
        val savedSha = prefs.getString("pending_update_sha256", null)
        if (savedId < 0L) return
        pendingUpdateDownloadId = savedId
        pendingUpdateSha256 = savedSha
        val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = manager.query(DownloadManager.Query().setFilterById(savedId))
        val status = try {
            if (cursor != null && cursor.moveToFirst()) {
                cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            } else DownloadManager.STATUS_FAILED
        } catch (_: Exception) {
            DownloadManager.STATUS_FAILED
        } finally {
            cursor?.close()
        }
        when (status) {
            DownloadManager.STATUS_SUCCESSFUL -> updateDownloadReceiver.onReceive(
                this,
                Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
                    .putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, savedId)
            )
            DownloadManager.STATUS_FAILED -> {
                prefs.edit().remove("pending_update_download_id").remove("pending_update_sha256").apply()
                pendingUpdateDownloadId = -1L
                pendingUpdateSha256 = null
                recordDevError("Updater", "A pending update download was no longer available after restart.")
            }
        }
    }

    private val updateDownloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id != pendingUpdateDownloadId) {
                recordDevError("Updater", "Ignored duplicate or stale completion event.")
                return
            }
            pendingUpdateDownloadId = -1L // Consume this completion while verification runs.
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val uri = manager.getUriForDownloadedFile(id)
            if (uri == null) {
                recordDevError("Updater", "Download completed but no APK content URI was returned.")
                prefs.edit().remove("pending_update_download_id").remove("pending_update_sha256").apply()
                Toast.makeText(this@MainActivity, "Update download failed. Please try again.", Toast.LENGTH_LONG).show()
                return
            }
            val expectedSha256 = pendingUpdateSha256 ?: prefs.getString("pending_update_sha256", null)
            if (!expectedSha256.isNullOrBlank()) {
                Thread {
                    val verified = try {
                        sha256Of(uri).equals(expectedSha256, ignoreCase = true)
                    } catch (error: Exception) {
                        recordDevError("Updater", "Could not verify downloaded APK checksum.", error)
                        false
                    }
                    if (verified) {
                        prefs.edit().remove("pending_update_download_id").remove("pending_update_sha256").apply()
                        pendingUpdateSha256 = null
                        runOnUiThread { launchUpdateInstaller(uri) }
                    } else {
                        manager.remove(id)
                        prefs.edit().remove("pending_update_download_id").remove("pending_update_sha256").apply()
                        pendingUpdateSha256 = null
                        runOnUiThread {
                            recordDevError("Updater", "Downloaded APK failed SHA-256 verification.")
                            Toast.makeText(this@MainActivity, "Update verification failed. The download was discarded.", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            } else {
                manager.remove(id)
                prefs.edit().remove("pending_update_download_id").remove("pending_update_sha256").apply()
                recordDevError("Updater", "No persisted checksum was available; refusing to install the downloaded APK.")
                Toast.makeText(this@MainActivity, "Update verification data is missing. The download was discarded.", Toast.LENGTH_LONG).show()
            }
        }
    }
    private data class TabState(var url: String = "rustite://home", var title: String = "New tab", var icon: Bitmap? = null, var group: String = "", var engineSession: GeckoSession? = null)

    private val backgroundColor = Color.rgb(10, 15, 20)
    private val panelColor = Color.rgb(23, 32, 40)
    private val accentColor = Color.rgb(225, 31, 52)
    private val textColor = Color.rgb(237, 245, 248)
    private val mutedColor = Color.rgb(160, 145, 150)
    @Volatile private var activePageHost: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::browser.isInitialized && browser.canGoBack) browser.goBack() else finish()
            }
        })
        // A fresh launcher-icon launch starts a new lock session. Internal Void/browser
        // navigation does not carry CATEGORY_LAUNCHER and keeps the current grant.
        if (intent.action == Intent.ACTION_MAIN &&
            intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true) {
            RustiteLaunchGate.revoke()
        }
        // Unlock authority stays in process memory, never in caller-controlled Intent extras.
        unlockedThisLaunch = RustiteLaunchGate.isGranted()
        if (!unlockedThisLaunch && prefs.getString("browser_lock_hash", null) != null) {
            showBrowserUnlockScreen()
            return
        }
        // MainActivity is the launcher gateway. Void is the default mode;
        // the traditional GeckoView browser is entered only through an explicit mode action.
        if (!intent.getBooleanExtra("rustite_open_browser", false)) {
            startActivity(Intent(this, VoidActivity::class.java))
            finish()
            return
        }
        migrateBrowserSessionPreferences()
        cloudSyncEnabled = prefs.getBoolean("cloud_sync_enabled", false)
        // WebView debugging is process-global; restore the explicit developer preference on launch.
        WebView.setWebContentsDebuggingEnabled(
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
                getSharedPreferences("rustite_dev_console", MODE_PRIVATE).getBoolean("web_debugging", false)
        )
        window.statusBarColor = backgroundColor
        val updateFilter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(updateDownloadReceiver, updateFilter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(updateDownloadReceiver, updateFilter)
        updateReceiverRegistered = true
        restorePendingUpdateDownload()
        window.navigationBarColor = backgroundColor
        window.attributes = window.attributes.apply { screenBrightness = prefs.getFloat("brightness", -1f) }
        window.decorView.systemUiVisibility = 0

        // Void opens Settings as a lightweight screen. Do not construct GeckoView,
        // create a GeckoSession, or allocate browser-only views for this task.
        settingsOnlyMode = intent.getBooleanExtra("rustite_open_settings", false)
        if (settingsOnlyMode) {
            val settingsRoot = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(backgroundColor)
            }
            browserRoot = settingsRoot
            setContentView(settingsRoot)
            recordDevEvent("Settings", "Opened lightweight Settings mode without initializing GeckoView")
            showSettings()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
            setBackgroundColor(backgroundColor)
        }

        browserRoot = root

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        toolbar.addView(makeButton("‹", panelColor, textColor, 42).apply {
            contentDescription = "Back"
            setOnClickListener { if (browser.canGoBack) browser.goBack() }
        })
        toolbar.addView(makeButton("›", panelColor, textColor, 42).apply {
            contentDescription = "Forward"
            setOnClickListener { if (browser.canGoForward) browser.goForward() }
        })

        address = EditText(this).apply {
            hint = "Search or enter website"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            textSize = 14f
            setTextColor(textColor)
            setHintTextColor(mutedColor)
            setPadding(dp(14), 0, dp(10), 0)
            background = rounded(Color.rgb(17, 17, 20), 16)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                    navigate(address.text.toString())
                    true
                } else false
            }
        }
        address.setOnLongClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menu.add("Paste and go").setOnMenuItemClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val pasted = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                if (pasted.isNotBlank()) navigate(pasted)
                true
            }
            popup.menu.add("Copy current link").setOnMenuItemClickListener {
                val current = browser.url.orEmpty()
                if (current.startsWith("http")) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Page link", current))
                    Toast.makeText(this, "Link copied.", Toast.LENGTH_SHORT).show()
                }
                true
            }
            popup.show()
            true
        }
        toolbar.addView(address, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            setMargins(dp(7), 0, dp(7), 0)
        })
        toolbar.addView(makeButton("VOID", panelColor, accentColor, 48).apply {
            contentDescription = "Open Rustite Void workspace"
            textSize = 10f
            setOnClickListener {
                startActivity(
                    Intent(this@MainActivity, VoidActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
                finish()
            }
        })
        toolbar.addView(makeButton("⌂", accentColor, Color.WHITE, 42).apply {
            contentDescription = "Home"
            setOnClickListener { loadHome() }
        })
        toolbar.addView(makeButton("⋮", panelColor, textColor, 42).apply {
            contentDescription = "Browser menu"
            setOnClickListener { showBrowserMenu(it) }
        })
        toolbar.addView(makeButton("◈", panelColor, accentColor, 42).apply {
            contentDescription = "Site ad and tracker protection"
            setOnClickListener { showSiteProtectionDialog() }
        })
        toolbar.addView(makeButton("⛶", panelColor, accentColor, 42).apply {
            contentDescription = "Fullscreen"
            setOnClickListener { setFullscreen(true) }
        })
        bottomToolbar = toolbar
        applyToolbarVisibility()

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(accentColor)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(panelColor)
            visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(9) })

        pageTitle = TextView(this).apply {
            text = "READY TO EXPLORE"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(mutedColor)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(3), dp(9), dp(3), dp(9))
            contentDescription = "Current page title. Tap to open tab overview."
            isClickable = true
            setOnClickListener { showTabOverview() }
        }
        root.addView(pageTitle)

        val contentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        tabRail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = rounded(panelColor, 14)
        }
        tabScroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(tabRail, FrameLayout.LayoutParams(-1, -2))
        }
browser = RustiteGeckoBrowserView(
            this,
            GeckoBrowserEngine.Settings(
                javaScriptEnabled = prefs.getBoolean("javascript", true),
                trackingProtectionEnabled = prefs.getBoolean("ad_block_enabled", true),
                privateMode = intent.getBooleanExtra("rustite_private_mode", false),
                imagesEnabled = prefs.getBoolean("load_images", true),
                blockThirdPartyCookies = prefs.getBoolean("block_third_party_cookies", true)
            ),
            GeckoBrowserEngine.Callbacks(
                onNavigationStarted = { url ->
                    runOnUiThread {
                        recordDevEvent("GeckoView", "Navigation started: $url")
                        hideQrPageAction()
                        pageLoadFailed = false
                        activePageHost = try { Uri.parse(url).host?.lowercase().orEmpty() } catch (_: Exception) { "" }
                        syncProtectionSettings()
                        resetCraneOverlay()
                        pageOverlay.visibility = View.GONE
                        loadingAnimator?.cancel()
                        uiHandler.removeCallbacks(showLoadingOverlay)
                        uiHandler.postDelayed(showLoadingOverlay, 450)
                        address.setText(if (url.startsWith(HOME_URL)) "rustite://home" else url)
                        if (tabs.isNotEmpty()) tabs[activeTab].url = if (url.startsWith(HOME_URL)) "rustite://home" else url
                        saveBrowserSession()
                    }
                },
                onLocationChanged = { url ->
                    runOnUiThread {
                        if (!address.hasFocus()) address.setText(if (url.startsWith(HOME_URL)) "rustite://home" else url)
                        if (tabs.isNotEmpty()) {
                            tabs[activeTab].url = if (url.startsWith(HOME_URL)) "rustite://home" else url
                            saveBrowserSession()
                        }
                    }
                },
                onPageFinished = { success ->
                    runOnUiThread {
                        recordDevEvent("GeckoView", "Navigation finished: ${browser.url ?: "(unknown URL)"} · success=$success")
                        pageLoadFailed = !success
                        val url = browser.url
                        activePageHost = try { Uri.parse(url ?: "").host?.lowercase().orEmpty() } catch (_: Exception) { "" }
                        applySiteControls(url)
                        uiHandler.removeCallbacks(showLoadingOverlay)
                        loadingAnimator?.cancel()
                        if (!pageLoadFailed) {
                            pageOverlay.visibility = View.GONE
                            scheduleQrPageScan()
                        } else {
                            hideQrPageAction()
                        }
                        if (tabs.isNotEmpty()) {
                            tabs[activeTab].url = if (url?.startsWith(HOME_URL) == true) "rustite://home" else url.orEmpty()
                            refreshTabRail()
                            saveBrowserSession()
                        }
                        if (url?.startsWith("http") == true) {
                            applyCosmeticAdCleanup()
                            if (url.contains("auth.openai.com", ignoreCase = true)) {
                                probeWebAuthnCapabilities()
                            }
                            if (!prefs.getBoolean("reader_mode_active", false)) checkAccountmarkForPage(url)
                        }
                    }
                },
                onProgressChanged = { value ->
                    runOnUiThread {
                        if (value == 100) recordDevEvent("GeckoView", "Page progress reached 100%")
                        progress.progress = value
                        progress.visibility = if (value in 1..99) View.VISIBLE else View.GONE
                    }
                },
                onTitleChanged = { title ->
                    runOnUiThread {
                        val safeTitle = title.ifBlank { "New tab" }
                        pageTitle.text = safeTitle.uppercase()
                        if (tabs.isNotEmpty()) {
                            tabs[activeTab].title = safeTitle
                            tabs[activeTab].url = browser.url?.let { if (it.startsWith(HOME_URL)) "rustite://home" else it } ?: tabs[activeTab].url
                            refreshTabRail()
                            saveBrowserSession()
                        }
                    }
                },
                onContentCrash = {
                    runOnUiThread {
                        recordDevLog("ERROR", "GeckoView", "The page content process crashed.", null)
                        pageLoadFailed = true
                        uiHandler.removeCallbacks(showLoadingOverlay)
                        loadingAnimator?.cancel()
                        pageOverlay.visibility = View.VISIBLE
                        loadingLabel.text = "GECKOVIEW CONTENT PROCESS STOPPED"
                    }
                },
                onPopupSessionCreated = { parent, child, url ->
                    runOnUiThread {
                        val parentIndex = tabs.indexOfFirst { it.engineSession === parent }
                        if (parentIndex >= 0) tabs[parentIndex].engineSession = parent
                        else if (activeTab in tabs.indices) tabs[activeTab].engineSession = parent
                        val safeWindow = url.startsWith("https://") || url.startsWith("http://") || url == "about:blank"
                        if (safeWindow) {
                            val initialUrl = if (url == "about:blank") "about:blank" else url
                            tabs.add(TabState(url = initialUrl, title = if (url == "about:blank") "New tab" else url, engineSession = child))
                            activeTab = tabs.lastIndex
                            showWebsiteSurface()
                            refreshTabRail()
                            saveBrowserSession()
                            recordDevEvent("GeckoView", "Opened popup in a separate tab session (${Uri.parse(url).scheme ?: "unknown"})")
                        } else {
                            browser.closeTabSession(child)
                        }
                    }
                },
                onExternalProtocolRequested = { url, _ ->
                    runOnUiThread { handleGeckoExternalProtocol(url) }
                },
                onBlockedExternalProtocol = { url ->
                    recordDevLog("INFO", "GeckoView", "Blocked automatic external protocol navigation: ${RustiteLogSanitizer.sanitizeUrl(url)}", null)
                },
                onLoadError = { url, error ->
                    runOnUiThread {
                        recordDevLog("ERROR", "GeckoView", "Page load failed: ${RustiteLogSanitizer.sanitizeUrl(url)} · $error", null)
                        pageLoadFailed = true
                        uiHandler.removeCallbacks(showLoadingOverlay)
                        loadingAnimator?.cancel()
                        pageOverlay.visibility = View.VISIBLE
                        loadingLabel.text = "GECKOVIEW COULD NOT LOAD THIS PAGE"
                        val retry = Button(this).apply {
                            text = "TRY AGAIN"
                            isAllCaps = false
                            setTextColor(Color.WHITE)
                            background = rounded(accentColor, 12)
                            setOnClickListener { browser.reload() }
                        }
                        if (pageOverlay.childCount < 5) pageOverlay.addView(retry, LinearLayout.LayoutParams(dp(140), dp(46)).apply { topMargin = dp(14) })
                    }
                },
                onDownloadRequested = { url, mimeType, disposition, _ ->
                    runOnUiThread { enqueueGeckoDownload(url, mimeType, disposition) }
                },
                onStartActivityForResult = { pendingIntent ->
                    requestWebAuthnActivity(pendingIntent)
                }
            )
        )
        browser.setBackgroundColor(Color.WHITE)

        var pullStartY = 0f
        var pullRefreshing = false
        browser.setBrowserTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    pullStartY = event.y
                    pullRefreshing = false
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastTapAt <= 520L &&
                        kotlin.math.abs(event.x - lastTapX) <= dp(48) &&
                        kotlin.math.abs(event.y - lastTapY) <= dp(48)) {
                        tripleTapCount++
                    } else tripleTapCount = 1
                    lastTapAt = now
                    lastTapX = event.x
                    lastTapY = event.y
                    if (tripleTapCount >= 3) {
                        tripleTapCount = 0
                        detectQrAtPagePoint(event.x, event.y)
                    }
                    if (kotlin.math.abs(event.y - pullStartY) > dp(28)) {
                        val pageUrl = browser.url
                        uiHandler.postDelayed({ scanQrPage(pageUrl) }, 350L)
                    }
                    pullRefreshing = false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (prefs.getBoolean("pull_refresh_enabled", true) && !pullRefreshing &&
                        browser.engine.view.scrollY <= 0 && event.y - pullStartY > dp(112)) {
                        pullRefreshing = true
                        Toast.makeText(this, "Refreshing page…", Toast.LENGTH_SHORT).show()
                        browser.reload()
                    }
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    pullRefreshing = false
                    tripleTapCount = 0
                }
            }
            false
        }

        val pageFrame = FrameLayout(this)
        pageFrame.addView(browser, FrameLayout.LayoutParams(-1, -1))
        homeRenderer = android.webkit.WebView(this).apply {
            setBackgroundColor(Color.rgb(7, 7, 9))
            visibility = View.GONE
            settings.javaScriptEnabled = false
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.blockNetworkLoads = true
            webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldOverrideUrlLoading(view: android.webkit.WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                    val target = request?.url ?: return true
                    if (target.scheme == "http" || target.scheme == "https") navigate(target.toString())
                    return true
                }
                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(view: android.webkit.WebView?, url: String?): Boolean {
                    val target = try { Uri.parse(url.orEmpty()) } catch (_: Exception) { return true }
                    if (target.scheme == "http" || target.scheme == "https") navigate(target.toString())
                    return true
                }
            }
        }
        pageFrame.addView(homeRenderer, FrameLayout.LayoutParams(-1, -1))
        pageOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(Color.rgb(17, 16, 23))
            visibility = View.GONE
            isClickable = true
        }
        val crane = TextView(this).apply {
            text = "🏗️"
            textSize = 58f
            gravity = Gravity.CENTER
            contentDescription = "Animated construction crane"
            tag = "crane"        }
        pageOverlay.addView(crane, LinearLayout.LayoutParams(-1, dp(76)))
        val cargo = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf("💣", "💣", "💣").forEachIndexed { i, symbol ->
            cargo.addView(TextView(this).apply {
                text = symbol
                textSize = 27f
                gravity = Gravity.CENTER
                tag = "cargo_$i"
            }, LinearLayout.LayoutParams(dp(42), dp(48)))
        }
        pageOverlay.addView(cargo)
        loadingLabel = TextView(this).apply {
            text = "RUSTITE CRANE CREW IS STACKING CARGO…"
            textSize = 11f
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            setPadding(0, dp(14), 0, dp(6))
        }
        pageOverlay.addView(loadingLabel)
        pageFrame.addView(pageOverlay, FrameLayout.LayoutParams(-1, -1))
        qrPageActionButton = makeButton("QR  ·  OPEN", Color.rgb(35, 20, 25), Color.WHITE, 118).apply {
            visibility = View.GONE
            elevation = dp(10).toFloat()
            setOnClickListener { handleDetectedPageQr() }
        }
        pageFrame.addView(qrPageActionButton, FrameLayout.LayoutParams(dp(132), dp(44), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(14), dp(18))
        })
        fullscreenButtonOverlay = makeButton("⛶", panelColor, accentColor, 48).apply {
            contentDescription = "Restore browser controls"
            visibility = View.GONE
            setOnClickListener { setFullscreen(false) }
        }
        pageFrame.addView(fullscreenButtonOverlay, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.END).apply { topMargin = dp(12); marginEnd = dp(12) })
        contentRow.addView(pageFrame, LinearLayout.LayoutParams(0, -1, 1f))
        contentRow.addView(tabScroll, LinearLayout.LayoutParams(dp(62), -1).apply { leftMargin = dp(7) })
        root.addView(contentRow, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(2) })
        root.addView(bottomToolbar, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(7) })
        setContentView(root)

        restoreBrowserSession()
        if (tabs.isEmpty()) tabs.add(TabState())
        activeTab = activeTab.coerceIn(0, tabs.lastIndex)
        refreshTabRail()
        if (savedInstanceState != null) {
            if (browser.restoreState(savedInstanceState) == null) {
                loadTabAt(activeTab)
            } else {
                tabs[activeTab].engineSession = browser.currentSession
                if (tabs[activeTab].url == "rustite://home") loadHome()
            }
        } else loadTabAt(activeTab)
        intent.getStringExtra("rustite_open_url")?.trim()?.takeIf {
            (it.startsWith("https://") || it.startsWith("http://")) && Uri.parse(it).host != null
        }?.let { requestedUrl ->
            root.post {
                if (!isFinishing && !isDestroyed) {
                    addTab()
                    navigate(requestedUrl)
                }
            }
        }
        if (intent.getBooleanExtra("rustite_open_settings", false)) {
            root.post { showSettings() }
        }
    }

    /**
     * Searchable tab switcher. It snapshots the live tab URL before rendering,
     * so the overview never displays a stale address for the active session.
     */
    private fun showTabOverview() {
        if (tabs.isEmpty()) return
        if (activeTab in tabs.indices && ::browser.isInitialized) {
            tabs[activeTab].url = normalizedTabUrl(browser.url)
            tabs[activeTab].engineSession = browser.currentSession
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(8))
        }
        val search = EditText(this).apply {
            hint = "Search tabs by title, address, or group"
            setSingleLine(true)
            textSize = 14f
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(panelColor, 12)
        }
        container.addView(search, LinearLayout.LayoutParams(-1, dp(48)))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(rows)
        }
        container.addView(scroll, LinearLayout.LayoutParams(-1, dp(390)).apply { topMargin = dp(10) })
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Tab overview · ${tabs.size}")
            .setView(container)
            .setNegativeButton("Done", null)
            .setPositiveButton("＋ New tab", null)
            .create()
        fun renderRows(query: String = "") {
            rows.removeAllViews()
            val needle = query.trim().lowercase()
            val matches = tabs.mapIndexedNotNull { index, tab ->
                val url = if (index == activeTab) normalizedTabUrl(browser.url) else tab.url
                val haystack = "${tab.title} $url ${tab.group}".lowercase()
                if (needle.isBlank() || haystack.contains(needle)) Triple(index, tab, url) else null
            }
            if (matches.isEmpty()) {
                rows.addView(TextView(this).apply {
                    text = "No tabs match that search."
                    setTextColor(mutedColor)
                    textSize = 13f
                    setPadding(dp(8), dp(18), dp(8), dp(18))
                })
            }
            matches.forEach { (index, tab, url) ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(7), dp(8))
                    background = rounded(if (index == activeTab) Color.rgb(45, 24, 32) else panelColor, 12)
                }
                val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                details.addView(TextView(this).apply {
                    text = (if (index == activeTab) "●  " else "") + tab.title.ifBlank { "New tab" }
                    textSize = 13f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(textColor)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                details.addView(TextView(this).apply {
                    text = (if (tab.group.isBlank()) "Ungrouped" else "Group · ${tab.group}") + "  ·  " + url
                    textSize = 10f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setTextColor(mutedColor)
                })
                row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(makeButton("Open", accentColor, Color.WHITE, 58).apply {
                    textSize = 10f
                    setOnClickListener {
                        switchTab(index)
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(dp(60), dp(38)).apply { leftMargin = dp(5) })
                row.addView(makeButton("×", backgroundColor, textColor, 38).apply {
                    textSize = 18f
                    contentDescription = "Close tab"
                    setOnClickListener {
                        closeTab(index)
                        dialog.setTitle("Tab overview · ${tabs.size}")
                        renderRows(search.text.toString())
                    }
                }, LinearLayout.LayoutParams(dp(40), dp(38)).apply { leftMargin = dp(4) })
                row.setOnClickListener {
                    switchTab(index)
                    dialog.dismiss()
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderRows(s?.toString().orEmpty())
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        renderRows()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                dialog.dismiss()
                addTab()
            }
        }
        dialog.show()
    }

    private fun showTabActionPopup() {
        if (tabs.isEmpty()) return
        tabActionPopup?.dismiss()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(12, 12, 15))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.rgb(145, 25, 42))
            }
        }
        card.addView(TextView(this).apply {
            text = "TAB CONTROL  ·  " + selectedTabs.size + " SELECTED"
            textSize = 10f
            setTextColor(accentColor)
            setPadding(dp(6), dp(2), dp(6), dp(8))
        })
        fun action(label: String, callback: () -> Unit) {
            card.addView(makeButton(label, panelColor, textColor, 42).apply {
                textSize = 12f
                setOnClickListener {
                    dismissTabActionPopup()
                    callback()
                }
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(6) })
        }
        action("＋  New tab") { addTab() }
        action("Restore recently closed tab") { restoreLastClosedTab() }
        action(if (tabsVisible) "Hide side tabs" else "Show side tabs") { toggleTabs() }
        action("Tab groups") { showTabGroups() }
        action("Select all tabs") {
            selectedTabs.clear()
            selectedTabs.addAll(tabs.indices)
            selectionMode = true
            refreshTabRail()
            showTabActionPopup()
        }
        if (selectedTabs.isNotEmpty()) {
            action("Close selected (" + selectedTabs.size + ")") { closeSelectedTabs() }
            action("Close other tabs") { closeOtherTabs() }
            action("Clear selection") {
                selectionMode = false
                selectedTabs.clear()
                refreshTabRail()
            }
        }
        val popup = android.widget.PopupWindow(card, dp(220), -2, false).apply {
            isOutsideTouchable = false
            isTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            elevation = dp(14).toFloat()
        }
        var startX = 0
        var startY = 0
        var popupX = dp(18)
        var popupY = dp(150)
        card.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX.toInt()
                    startY = event.rawY.toInt()
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    popupX = (popupX + event.rawX.toInt() - startX).coerceAtLeast(0)
                    popupY = (popupY + event.rawY.toInt() - startY).coerceAtLeast(dp(24))
                    startX = event.rawX.toInt()
                    startY = event.rawY.toInt()
                    if (popup.isShowing) popup.update(popupX, popupY, -1, -1)
                    true
                }
                else -> false
            }
        }
        popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.START, popupX, popupY)
        tabActionPopup = popup
    }

    private fun dismissTabActionPopup() {
        tabActionPopup?.dismiss()
        tabActionPopup = null
    }

    /**
     * Persist browser-owned tab metadata without allowing a transient null/blank
     * Gecko URL to replace the last known tab URL. Navigation callbacks can fire
     * several times during one page load, so coalesce their writes until the UI
     * settles. Lifecycle checkpoints can still force a synchronous disk write
     * before Android reclaims the process.
     */
    private fun saveBrowserSession(forceDisk: Boolean = false) {
        if (settingsOnlyMode) return
        uiHandler.removeCallbacks(browserSessionSaveRunnable)
        if (forceDisk) {
            persistBrowserSession(forceDisk = true)
        } else {
            uiHandler.postDelayed(browserSessionSaveRunnable, BROWSER_SESSION_SAVE_DEBOUNCE_MS)
        }
    }

    /** Flush pending metadata before code that immediately reads the stored window list. */
    private fun flushBrowserSession() {
        uiHandler.removeCallbacks(browserSessionSaveRunnable)
        persistBrowserSession(forceDisk = false)
    }

    private fun persistBrowserSession(forceDisk: Boolean) {
        if (tabs.isEmpty()) {
            tabs.add(TabState())
            activeTab = 0
        }
        if (::browser.isInitialized && activeTab in tabs.indices) {
            val liveUrl = browser.url
            if (!liveUrl.isNullOrBlank()) {
                tabs[activeTab].url = normalizedTabUrl(liveUrl)
            }
        }

        val activeIndex = activeTab.coerceIn(0, tabs.lastIndex)
        val storedTabs = org.json.JSONArray()
        tabs.forEach { tab ->
            storedTabs.put(org.json.JSONObject().apply {
                put("url", normalizedTabUrl(tab.url))
                put("title", tab.title.ifBlank { "New tab" })
                put("group", tab.group)
            })
        }

        val editor = browserSessionPrefs.edit()
            .putString("session_tabs", storedTabs.toString())
            .putInt("session_active_tab", activeIndex)

        val windows = windowsJson()
        val activeWindowId = browserSessionPrefs.getString("active_browser_window", null)
        if (!activeWindowId.isNullOrBlank()) {
            for (i in 0 until windows.length()) {
                val item = windows.optJSONObject(i) ?: continue
                if (item.optString("id") == activeWindowId) {
                    item.put("tabs", storedTabs)
                    item.put("activeTab", activeIndex)
                    editor.putString("browser_windows", windows.toString())
                    break
                }
            }
        }

        if (forceDisk) editor.commit() else editor.apply()
        if (cloudSyncEnabled) scheduleCloudSync()
    }

    /**
     * Move existing browser-session metadata out of the shared settings file.
     * The shared file also contains large Void workspace JSON, so forcing a
     * synchronous tab save there could block the UI during lifecycle shutdown.
     */
    private fun migrateBrowserSessionPreferences() {
        val keys = listOf(
            "session_tabs",
            "session_active_tab",
            "browser_windows",
            "active_browser_window",
            "recently_closed_tabs"
        )
        val editor = browserSessionPrefs.edit()
        var copied = false
        for (key in keys) {
            if (browserSessionPrefs.contains(key) || !prefs.contains(key)) continue
            when (val value = prefs.all[key]) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    editor.putStringSet(key, value as Set<String>)
                }
            }
            copied = true
        }
        if (copied && editor.commit()) {
            val cleanup = prefs.edit()
            keys.forEach { cleanup.remove(it) }
            cleanup.apply()
        }
    }

    private fun windowsJson() = try {
        org.json.JSONArray(browserSessionPrefs.getString("browser_windows", "[]"))
    } catch (_: Exception) {
        org.json.JSONArray()
    }

    private fun snapshotCurrentTabs(): org.json.JSONArray {
        val result = org.json.JSONArray()
        tabs.forEach { result.put(org.json.JSONObject().put("url", normalizedTabUrl(it.url)).put("title", it.title).put("group", it.group)) }
        return result
    }

    private fun showWindowManager() {
        flushBrowserSession()
        var windows = windowsJson()
        if (windows.length() == 0) {
            val id = java.util.UUID.randomUUID().toString()
            windows.put(org.json.JSONObject().put("id", id).put("name", "Window 1").put("tabs", snapshotCurrentTabs()).put("activeTab", activeTab))
            browserSessionPrefs.edit().putString("browser_windows", windows.toString()).putString("active_browser_window", id).apply()
        }
        windows = windowsJson()
        val activeId = browserSessionPrefs.getString("active_browser_window", "")
        val choices = ArrayList<String>()
        for (i in 0 until windows.length()) {
            val item = windows.optJSONObject(i) ?: continue
            choices.add((if (item.optString("id") == activeId) "● " else "○ ") + item.optString("name") + "  ·  " + (item.optJSONArray("tabs")?.length() ?: 0) + " tabs")
        }
        choices.add("+ Create new window")
        android.app.AlertDialog.Builder(this).setTitle("Browser windows").setItems(choices.toTypedArray()) { _, selected ->
            if (selected == choices.lastIndex) createBrowserWindow() else {
                val chosen = windows.optJSONObject(selected) ?: return@setItems
                manageBrowserWindow(chosen)
            }
        }.setNegativeButton("Done", null).show()
    }

    private fun createBrowserWindow() {
        flushBrowserSession()
        val oldSessions = tabs.mapNotNull { it.engineSession }
        val windows = windowsJson()
        val id = java.util.UUID.randomUUID().toString()
        val newWindow = org.json.JSONObject().put("id", id).put("name", "Window " + (windows.length() + 1)).put("tabs", org.json.JSONArray().put(org.json.JSONObject().put("url", "rustite://home").put("title", "New tab"))).put("activeTab", 0)
        windows.put(newWindow)
        browserSessionPrefs.edit().putString("browser_windows", windows.toString()).putString("active_browser_window", id).putString("session_tabs", newWindow.getJSONArray("tabs").toString()).putInt("session_active_tab", 0).apply()
        tabs.clear(); tabs.add(TabState()); activeTab = 0; selectedTabs.clear(); selectionMode = false
        val newSession = browser.createTabSession()
        tabs[0].engineSession = newSession
        refreshTabRail(); loadHome(); oldSessions.filter { it !== newSession }.forEach { browser.closeTabSession(it) }; saveBrowserSession()
        Toast.makeText(this, "New window created", Toast.LENGTH_SHORT).show()
    }

    private fun switchBrowserWindow(item: org.json.JSONObject) {
        saveBrowserSession()
        val oldSessions = tabs.mapNotNull { it.engineSession }
        val saved = item.optJSONArray("tabs") ?: org.json.JSONArray()
        tabs.clear()
        for (i in 0 until saved.length()) {
            val tab = saved.optJSONObject(i) ?: continue
            tabs.add(TabState(normalizedTabUrl(tab.optString("url")), tab.optString("title", "New tab"), group = tab.optString("group", "")))
        }
        if (tabs.isEmpty()) tabs.add(TabState())
        activeTab = item.optInt("activeTab", 0).coerceIn(0, tabs.lastIndex)
        browserSessionPrefs.edit().putString("active_browser_window", item.optString("id")).putString("session_tabs", saved.toString()).putInt("session_active_tab", activeTab).apply()
        selectedTabs.clear(); selectionMode = false; refreshTabRail(); loadTabAt(activeTab)
        oldSessions.forEach { browser.closeTabSession(it) }
    }

    private fun manageBrowserWindow(item: org.json.JSONObject) {
        android.app.AlertDialog.Builder(this).setTitle(item.optString("name")).setItems(arrayOf("Switch to this window", "Rename", "Close")) { _, action ->
            if (action == 0) {
                if (item.optString("id") != browserSessionPrefs.getString("active_browser_window", "")) switchBrowserWindow(item)
                else showWindowManager()
            } else if (action == 1) {
                val field = EditText(this).apply { setText(item.optString("name")); setSingleLine(true) }
                android.app.AlertDialog.Builder(this).setTitle("Rename window").setView(field).setPositiveButton("Save") { _, _ ->
                    val name = field.text.toString().trim().take(36)
                    if (name.isNotEmpty()) { item.put("name", name); browserSessionPrefs.edit().putString("browser_windows", windowsJson().toString()).apply() }
                    showWindowManager()
                }.setNegativeButton("Cancel", null).show()
            } else {
                val windows = windowsJson(); val id = item.optString("id")
                for (i in windows.length() - 1 downTo 0) if (windows.optJSONObject(i)?.optString("id") == id) windows.remove(i)
                if (windows.length() == 0) { browserSessionPrefs.edit().putString("browser_windows", "[]").remove("active_browser_window").apply(); createBrowserWindow() }
                else { browserSessionPrefs.edit().putString("browser_windows", windows.toString()).apply(); if (id == browserSessionPrefs.getString("active_browser_window", "")) switchBrowserWindow(windows.optJSONObject(0)!!) else showWindowManager() }
            }
        }.show()
    }


    private fun restoreBrowserSession() {
        tabs.clear()
        val raw = browserSessionPrefs.getString("session_tabs", null)
        if (raw.isNullOrBlank()) {
            tabs.add(TabState())
            activeTab = 0
            return
        }
        try {
            val storedTabs = org.json.JSONArray(raw)
            for (i in 0 until storedTabs.length()) {
                val item = storedTabs.optJSONObject(i) ?: continue
                val url = item.optString("url", "rustite://home")
                tabs.add(TabState(
                    url = normalizedTabUrl(url),
                    title = item.optString("title", "New tab").ifBlank { "New tab" },
                    group = item.optString("group", "")
                ))
            }
            if (tabs.isEmpty()) tabs.add(TabState())
            activeTab = browserSessionPrefs.getInt("session_active_tab", 0).coerceIn(0, tabs.lastIndex)
        } catch (_: Exception) {
            // Recover to one clean tab without crashing browser startup.
            tabs.clear()
            tabs.add(TabState())
            activeTab = 0
        }
    }


    private fun hideQrPageAction() {
        detectedQrPayload = null
        qrPageActionButton?.visibility = View.GONE
    }

    private fun showQrPageAction(payload: String) {
        val clean = payload.trim()
        if (clean.isBlank()) return
        detectedQrPayload = clean
        qrPageActionButton?.visibility = View.VISIBLE
    }

    private fun scheduleQrPageScan() {
        hideQrPageAction()
        val pageUrl = browser.url
        // Images below the fold and lazy-loaded SVGs may not exist at first paint.
        listOf(900L, 1900L, 3400L).forEach { delay ->
            uiHandler.postDelayed({ scanQrPage(pageUrl) }, delay)
        }
    }

    private fun scanQrPage(pageUrl: String?) {
        if (pageUrl.isNullOrBlank() || isFinishing || isDestroyed || browser.url != pageUrl) return
        browser.evaluateJavascript(RustiteQrPageDetector.SCAN_PAGE_SCRIPT) { raw ->
            runOnUiThread {
                if (browser.url != pageUrl || isFinishing || isDestroyed) return@runOnUiThread
                RustiteQrPageDetector.decodeResults(raw).firstOrNull()?.let(::showQrPageAction)
            }
        }
    }

    private fun detectQrAtPagePoint(x: Float, y: Float) {
        browser.evaluateJavascript(RustiteQrPageDetector.tripleTapScript(x / resources.displayMetrics.density, y / resources.displayMetrics.density)) { raw ->
            runOnUiThread {
                val dataUri = try {
                    org.json.JSONTokener(raw ?: "").nextValue() as? String
                } catch (_: Exception) { null }
                val decoded = dataUri?.let(RustiteQrPageDetector::decodeDataUri)
                if (decoded != null) {
                    showQrPageAction(decoded)
                    Toast.makeText(this, "QR code detected.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        this,
                        "No readable QR code in that image. Some cross-origin images cannot be inspected by the page.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun handleDetectedPageQr() {
        val payload = detectedQrPayload ?: return
        if (payload.startsWith("otpauth://", ignoreCase = true)) {
            try {
                OtpAuthUriParser.parse(payload)
            } catch (error: Exception) {
                Toast.makeText(this, error.message ?: "Unsupported authenticator QR code.", Toast.LENGTH_LONG).show()
                return
            }
            startActivity(Intent(this, RustiteAuthenticatorActivity::class.java)
                .putExtra(RustiteAuthenticatorActivity.EXTRA_PROVISIONING_URI, payload))
            hideQrPageAction()
            return
        }

        val destination = try { Uri.parse(payload) } catch (_: Exception) { null }
        if (destination == null || destination.scheme !in listOf("http", "https") ||
            destination.host.isNullOrBlank() || !destination.userInfo.isNullOrBlank()
        ) {
            android.app.AlertDialog.Builder(this)
                .setTitle("QR code detected")
                .setMessage("This QR code does not contain a supported website link or authenticator setup.")
                .setPositiveButton("Close", null)
                .show()
            hideQrPageAction()
            return
        }
        val safeUrl = destination.toString()
        android.app.AlertDialog.Builder(this)
            .setTitle("Open QR link in a new tab?")
            .setMessage("Destination:\n${destination.host}\n\nRustite will open this link only after your confirmation.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open new tab") { _, _ ->
                addTab()
                browser.loadUrl(safeUrl)
                if (tabs.isNotEmpty()) {
                    tabs[activeTab].url = safeUrl
                    saveBrowserSession()
                }
            }
            .show()
        hideQrPageAction()
    }

    /** Hides common ad-slot wrappers without rescanning the whole document on every mutation. */
    private fun applyCosmeticAdCleanup() {
        if (!prefs.getBoolean("javascript", true) || !::browser.isInitialized) return
        val script = """
            (function(){
              if(window.__rustiteCosmeticAds) return;
              window.__rustiteCosmeticAds=true;
              const selectors=[
                '[id^="google_ads_"]','[id^="div-gpt-ad"]','[id*="ad-slot"]','[id*="ad_slot"]',
                '[class*="ad-slot"]','[class*="ad_slot"]','[class^="advert"]','[class*="advertisement"]',
                '[class*="banner-ad"]','[class*="sponsored-ad"]','[data-ad-slot]','[data-ad-unit]','[aria-label="Advertisement"]'
              ].join(',');
              const hiddenPattern=/(^|[ _-])(ad|ads|advert|advertisement|adslot|ad-slot)([ _-]|$)/i;
              const hideMatch=(element)=>{
                let node=element;
                for(let depth=0;depth<3 && node && node!==document.body;depth++){
                  const key=((node.id||'')+' '+(typeof node.className==='string'?node.className:'')).toLowerCase();
                  if(depth===0 || hiddenPattern.test(key)){
                    node.style.setProperty('display','none','important');
                    node.style.setProperty('min-height','0','important');
                    node.style.setProperty('height','0','important');
                    node.style.setProperty('margin','0','important');
                    node.style.setProperty('padding','0','important');
                    node.style.setProperty('border','0','important');
                  } else break;
                  node=node.parentElement;
                }
              };
              const scan=(root)=>{
                if(!root || root.nodeType!==1) return;
                if(root.matches(selectors)) hideMatch(root);
                root.querySelectorAll(selectors).forEach(hideMatch);
              };
              // One initial scan, then only scan newly inserted subtrees.
              scan(document.documentElement);
              let scheduled=false;
              const pendingRoots=new Set();
              const observer=new MutationObserver(records=>{
                for(const record of records){
                  for(const node of record.addedNodes){
                    if(node.nodeType===1) pendingRoots.add(node);
                  }
                }
                if(scheduled || pendingRoots.size===0) return;
                scheduled=true;
                requestAnimationFrame(()=>{
                  scheduled=false;
                  const roots=Array.from(pendingRoots);
                  pendingRoots.clear();
                  roots.forEach(scan);
                });
              });
              observer.observe(document.documentElement,{childList:true,subtree:true});
            })();
        """.trimIndent()
        browser.evaluateJavascript(script, null)
    }

    /** Synchronize Rustite's local filter preferences with the bundled GeckoView extension. */
    private fun syncProtectionSettings() {
        if (!::browser.isInitialized) return
        val exceptions = prefs.getStringSet("ad_block_site_exceptions", emptySet()) ?: emptySet()
        val payload = org.json.JSONObject()
            .put("type", "rustite-protection-config")
            .put("enabled", prefs.getBoolean("ad_block_enabled", true))
            .put("exceptions", org.json.JSONArray().apply { exceptions.forEach { put(it) } })
        browser.evaluateJavascript("browser.runtime.sendMessage($payload)", null)
    }

    private fun clearProtectionReport() {
        if (!::browser.isInitialized) return
        val payload = org.json.JSONObject().put("type", "rustite-protection-clear")
        browser.evaluateJavascript("browser.runtime.sendMessage($payload)", null)
    }

    private fun showProtectionReport() {
        if (!::browser.isInitialized) return
        val host = activePageHost
        if (host.isBlank()) {
            Toast.makeText(this, "Open a website to view its protection report.", Toast.LENGTH_SHORT).show()
            return
        }
        val payload = org.json.JSONObject()
            .put("type", "rustite-protection-report")
            .put("pageHost", host)
        browser.evaluateJavascript("browser.runtime.sendMessage($payload)") { raw ->
            runOnUiThread {
                val reportText = try {
                    val decoded = try {
                        org.json.JSONObject(raw ?: "{}")
                    } catch (_: Exception) {
                        val unwrapped = org.json.JSONTokener(raw ?: "{}").nextValue() as? String ?: "{}"
                        org.json.JSONObject(unwrapped)
                    }
                    val total = decoded.optInt("total", 0)
                    val ads = decoded.optInt("ads", 0)
                    val trackers = decoded.optInt("trackers", 0)
                    val events = decoded.optJSONArray("events") ?: org.json.JSONArray()
                    val scope = host.ifBlank { "all sites" }
                    buildString {
                        append("Scope: ").append(scope).append("\n")
                        append("Protection: ").append(if (decoded.optBoolean("enabled", true)) "ON" else "OFF").append("\n")
                        val exceptions = prefs.getStringSet("ad_block_site_exceptions", emptySet()) ?: emptySet()
                        append("Site exception: ").append(if (host in exceptions) "ACTIVE" else "none").append("\n")
                        append("Ruleset: ").append(decoded.optString("ruleVersion", "bundled")).append(" · ").append(decoded.optInt("ruleCount", 0)).append(" rules\n")
                        append("Blocked requests: ").append(total).append("\n")
                        append("Ads: ").append(ads).append("  ·  Trackers: ").append(trackers).append("\n\n")
                        if (total == 0) {
                            append("No requests matched Rustite's bundled filter rules in this scope yet. The rules are shipped with Rustite and updated through app releases. GeckoView's built-in Enhanced Tracking Protection may also block trackers independently; those engine-level events are not included in this counter.")
                        } else {
                            append("RECENT BLOCKS\n")
                            for (i in 0 until minOf(events.length(), 30)) {
                                val item = events.optJSONObject(i) ?: continue
                                val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                                    .format(java.util.Date(item.optLong("time")))
                                append(time).append("  ·  ").append(item.optString("requestHost", "unknown"))
                                    .append("  ·  ").append(item.optString("category", "blocked").uppercase())
                                    .append("  ·  ").append(item.optString("type", "request"))
                                    .append("\n")
                            }
                            append("\nOnly the request host, page host, resource type and time are stored. URL paths, search terms and query strings are not recorded.")
                        }
                    }
                } catch (_: Exception) {
                    "The protection extension is still starting, or its report is temporarily unavailable. Reload the page and try again."
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Rustite protection report")
                    .setMessage(reportText)
                    .setNeutralButton("Clear report") { _, _ -> clearProtectionReport(); Toast.makeText(this, "Local protection report cleared.", Toast.LENGTH_SHORT).show() }
                    .setPositiveButton("Close", null)
                    .show()
            }
        }
    }

    private fun showSiteProtectionDialog() {
        val host = activePageHost
        if (host.isBlank()) {
            Toast.makeText(this, "Open a website to manage its protection.", Toast.LENGTH_SHORT).show()
            return
        }
        val exceptions = prefs.getStringSet("ad_block_site_exceptions", emptySet())?.toMutableSet() ?: mutableSetOf()
        val excepted = host in exceptions
        val enabled = prefs.getBoolean("ad_block_enabled", true)
        val choices = arrayOf(
            if (enabled) "Turn off blocking for all sites" else "Turn on blocking for all sites",
            if (excepted) "Resume Rustite filters on this site" else "Pause Rustite filters on this site",
            "Protection report",
            "Privacy settings"
        )
        android.app.AlertDialog.Builder(this).setTitle("Site protection · $host").setItems(choices) { _, choice ->
            when (choice) {
                0 -> {
                    prefs.edit().putBoolean("ad_block_enabled", !enabled).apply()
                    browser.setTrackingProtectionEnabledForAllTabs(!enabled)
                    syncProtectionSettings()
                    browser.reload()
                }
                1 -> {
                    if (excepted) exceptions.remove(host) else exceptions.add(host)
                    prefs.edit().putStringSet("ad_block_site_exceptions", exceptions.toSet()).apply()
                    syncProtectionSettings()
                    browser.reload()
                }
                2 -> showProtectionReport()
                3 -> showSettings()
            }
        }.show()
    }

    private fun makeButton(label: String, fill: Int, foreground: Int, size: Int): Button =
        Button(this).apply {
            text = label
            textSize = if (label.length == 1) 23f else 14f
            setTextColor(foreground)
            isAllCaps = false
            minWidth = dp(size)
            minimumWidth = dp(size)
            minHeight = dp(size)
            minimumHeight = dp(size)
            setPadding(0, 0, 0, 0)
            background = rounded(fill, 14)
            stateListAnimator = null
            setOnTouchListener { view, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(85).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(android.view.animation.OvershootInterpolator(1.25f)).start()
                }
                false
            }
        }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun openSplitScreenBrowser() {
        saveBrowserSession()
        val launch = Intent(this, MainActivity::class.java).apply {
            action = "dev.rustite.OPEN_SECOND_BROWSER"
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            putExtra("rustite_open_browser", true)
        }
        try {
            startActivity(launch)
            Toast.makeText(this, "Second browser opened. Use Android Recents to choose Split screen or a floating window.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            recordDevError("Multi-window", "Could not open a second browser instance.", error)
            Toast.makeText(this, "Could not open another browser window.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showFloatingBrowser() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.rgb(12, 15, 20))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), accentColor)
            }
            clipToOutline = true
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(4), dp(5), dp(4))
            setBackgroundColor(Color.rgb(25, 30, 38))
        }
        val label = TextView(this).apply {
            text = "RUSTITE · MINI BROWSER"
            textSize = 10f
            setTextColor(accentColor)
            maxLines = 1
        }
        header.addView(label, LinearLayout.LayoutParams(0, dp(38), 1f))
        val close = makeButton("×", panelColor, textColor, 38).apply {
            textSize = 19f
            contentDescription = "Close floating browser"
        }
        header.addView(close, LinearLayout.LayoutParams(dp(38), dp(38)))
        panel.addView(header)

        val miniAddress = EditText(this).apply {
            hint = "Search or enter URL"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            textSize = 12f
            setTextColor(textColor)
            setHintTextColor(mutedColor)
            setPadding(dp(10), 0, dp(8), 0)
            background = rounded(Color.rgb(18, 20, 25), 10)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        panel.addView(miniAddress, LinearLayout.LayoutParams(-1, dp(42)).apply {
            setMargins(dp(8), dp(7), dp(8), dp(7))
        })
        val miniBrowser = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = prefs.getBoolean("javascript", true)
            settings.domStorageEnabled = true
            settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.safeBrowsingEnabled = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            RustiteWebAuth.enable(this)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val scheme = request?.url?.scheme?.lowercase()
                    return scheme !in listOf("http", "https")
                }
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    miniAddress.setText(url.orEmpty())
                }
            }
            webChromeClient = WebChromeClient()
            loadUrl("https://www.google.com")
        }
        panel.addView(miniBrowser, LinearLayout.LayoutParams(-1, 0, 1f))
        miniAddress.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                val query = miniAddress.text.toString().trim()
                if (query.isNotEmpty()) {
                    val target = if (query.startsWith("https://") || query.startsWith("http://")) query
                    else if (query.contains(".") && !query.contains(" ")) "https://$query"
                    else "https://www.google.com/search?q=" + Uri.encode(query)
                    miniBrowser.loadUrl(target)
                }
                true
            } else false
        }

        val popup = android.widget.PopupWindow(panel, dp(310), dp(430), false).apply {
            isTouchable = true
            isFocusable = true
            isOutsideTouchable = false
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            elevation = dp(18).toFloat()
        }
        close.setOnClickListener { popup.dismiss() }
        var lastX = 0f
        var lastY = 0f
        var posX = dp(16)
        var posY = dp(110)
        header.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX; lastY = event.rawY; true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    posX = (posX + event.rawX - lastX).toInt().coerceAtLeast(0)
                    posY = (posY + event.rawY - lastY).toInt().coerceAtLeast(dp(24))
                    lastX = event.rawX; lastY = event.rawY
                    if (popup.isShowing) popup.update(posX, posY, -1, -1)
                    true
                }
                else -> false
            }
        }
        popup.setOnDismissListener {
            miniBrowser.stopLoading()
            miniBrowser.destroy()
        }
        popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.START, posX, posY)
    }

    private fun duplicateCurrentTab() {
        if (tabs.isEmpty()) return
        val source = tabs.getOrNull(activeTab)
        val url = normalizedTabUrl(browser.url)
        val session = browser.createTabSession()
        val insertAt = (activeTab + 1).coerceIn(0, tabs.size)
        tabs.add(insertAt, TabState(
            url = url,
            title = source?.title ?: url,
            group = source?.group.orEmpty(),
            engineSession = session
        ))
        activeTab = insertAt
        selectionMode = false
        selectedTabs.clear()
        refreshTabRail()
        if (url == "rustite://home") loadHome() else {
            showWebsiteSurface()
            browser.loadUrl(url)
        }
        saveBrowserSession()
    }

    private fun copyCurrentUrl() {
        val url = normalizedTabUrl(browser.url)
        if (url == "rustite://home") {
            Toast.makeText(this, "There is no website URL to copy yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Page URL", url))
        Toast.makeText(this, "Page URL copied.", Toast.LENGTH_SHORT).show()
    }

    private fun showKeyboardShortcuts() {
        val shortcuts = """
            Ctrl + L     Focus address bar
            Ctrl + T     New tab
            Ctrl + Shift + T     Reopen closed tab
            Ctrl + W     Close current tab (when multiple tabs are open)
            Ctrl + Tab     Next tab
            Ctrl + Shift + Tab     Previous tab
            Ctrl + R     Reload page
            Ctrl + F     Find in page
            Ctrl + D     Bookmark page
            Ctrl + Shift + J     Developer console
        """.trimIndent()
        android.app.AlertDialog.Builder(this)
            .setTitle("Keyboard shortcuts")
            .setMessage(shortcuts)
            .setPositiveButton("Got it", null)
            .show()
    }

    private fun showBrowserMenu(anchor: View) {
        // Keep this menu focused on actions used while browsing. App-wide and
        // maintenance controls live in Settings.
        val entries = mutableListOf<Pair<String, () -> Unit>>()
        entries.add("Bookmark this page" to { addCurrentBookmark() })
        entries.add("Saved bookmarks" to { showBookmarks() })
        entries.add("Homepage shortcuts" to { showHomeShortcutsManager() })
        entries.add("Tab overview" to { showTabOverview() })
        entries.add("Tab management popup" to { showTabActionPopup() })
        entries.add("Duplicate current tab" to { duplicateCurrentTab() })
        entries.add("Pin current page to Void" to {
            val target = browser.url.orEmpty()
            if (target.startsWith("https://") || target.startsWith("http://")) {
                startActivity(Intent(this, VoidActivity::class.java).putExtra("rustite_void_add_url", target))
            } else Toast.makeText(this, "Open a website before pinning it to Void.", Toast.LENGTH_SHORT).show()
        })
        entries.add("Copy current URL" to { copyCurrentUrl() })
        entries.add("Keyboard shortcuts" to { showKeyboardShortcuts() })
        entries.add("Browser windows" to { showWindowManager() })
        entries.add("Open split-screen browser" to { openSplitScreenBrowser() })
        entries.add("Floating pop-up browser" to { showFloatingBrowser() })
        entries.add("Downloads" to { showDownloads() })
        entries.add("Send page to my devices" to { sendCurrentPageToRelay() })
        entries.add("Rustite Relay inbox" to { showRelayInbox() })
        entries.add("Rustite Marketplace" to { startActivity(Intent(this, ComponentStoreActivity::class.java)) })
        entries.add("Rustite Authenticator" to { startActivity(Intent(this, RustiteAuthenticatorActivity::class.java)) })
        entries.add("Rustite Sentinel · Security Centre" to { startActivity(Intent(this, RustiteSentinelActivity::class.java)) })
        entries.add("Developer console" to { showDeveloperConsole() })
        entries.add("Home" to { loadHome() })
        entries.add("Find in page" to { browser.showFindDialog(null, true) })
        entries.add("Site controls" to { showSiteControls() })
        entries.add("Protection report" to { showProtectionReport() })
        entries.add("Settings" to { showSettings() })
        entries.add("Accountmark · saved logins" to { showAccountmarkManager() })
        entries.add((if (prefs.getBoolean("reader_mode_active", false)) "Exit reader mode" else "Reader mode") to { toggleReaderMode() })
        entries.add("Share page" to {
            val share = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, browser.url ?: HOME_URL) }
            startActivity(Intent.createChooser(share, "Share page"))
        })

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(12, 12, 15))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(105, 24, 36))
            }
        }
        panel.addView(TextView(this).apply {
            text = "RUSTITE  /  MENU"; textSize = 11f; letterSpacing = 0.12f
            setTextColor(accentColor); setPadding(dp(8), dp(5), 0, dp(10))
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var popup: android.widget.PopupWindow
        entries.forEachIndexed { index, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(if (index % 2 == 0) Color.rgb(23, 23, 27) else Color.rgb(16, 16, 19), 11)
                setPadding(dp(12), 0, dp(8), 0)
            }
            row.addView(TextView(this).apply {
                text = item.first; textSize = 13.5f; setTextColor(textColor); gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            row.addView(TextView(this).apply {
                text = "›"; textSize = 22f; setTextColor(accentColor); gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(dp(20), dp(44)))
            row.setOnClickListener { popup.dismiss(); item.second.invoke() }
            list.addView(row, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(5) })
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        val availableHeight = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val popupHeight = minOf(dp(entries.size * 49 + 45), availableHeight)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, popupHeight - dp(45)))
        popup = android.widget.PopupWindow(panel, dp(300), popupHeight, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            elevation = dp(12).toFloat()
        }
        popup.showAsDropDown(anchor, 0, dp(4), Gravity.END)
    }

    // Local-only diagnostic log. Event logging is opt-in; credentials and URL query strings are redacted.
    private fun recordDevError(source: String, message: String, error: Throwable? = null) {
        recordDevLog("ERROR", source, message, error)
    }

    private fun recordDevEvent(source: String, message: String) {
        val enabled = getSharedPreferences("rustite_dev_console", MODE_PRIVATE)
            .getBoolean("event_logging", true)
        if (enabled) recordDevLog("INFO", source, message, null)
    }

    private fun recordDevLog(level: String, source: String, message: String, error: Throwable?) {
        try {
            val store = getSharedPreferences("rustite_dev_console", MODE_PRIVATE)
            val logs = org.json.JSONArray(store.getString("entries", "[]") ?: "[]")
            val detail = message + if (error == null) "" else "\n" + android.util.Log.getStackTraceString(error)
            val redacted = RustiteLogSanitizer.sanitize(detail).take(12000)
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            logs.put(org.json.JSONObject().put("time", stamp).put("level", level).put("source", RustiteLogSanitizer.sanitize(source).take(100)).put("detail", redacted))
            val trimmed = org.json.JSONArray()
            for (i in maxOf(0, logs.length() - 250) until logs.length()) trimmed.put(logs.getJSONObject(i))
            store.edit().putString("entries", trimmed.toString()).apply()
            // Never send the unsanitized message or exception to Logcat.
            android.util.Log.println(if (level == "ERROR") android.util.Log.ERROR else android.util.Log.INFO,
                "RustiteDevConsole", "${RustiteLogSanitizer.sanitize(source)}: $redacted")
        } catch (_: Exception) { }
    }

    private fun showDeveloperConsole() {
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16)); setBackgroundColor(backgroundColor) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(makeButton("‹", panelColor, textColor, 44).apply {
            contentDescription = "Back to browser"
            setOnClickListener { if (settingsOnlyMode) finish() else setContentView(browserRoot) }
        })
        header.addView(TextView(this).apply { text = "  DEVELOPER CONSOLE"; textSize = 18f; setTextColor(textColor); typeface = android.graphics.Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        screen.addView(header)
        screen.addView(TextView(this).apply { text = "On-device diagnostic history · newest entries last · maximum 250 entries"; textSize = 12f; setTextColor(mutedColor); setPadding(0, dp(10), 0, dp(12)) })
        screen.addView(makeButton("Inspect Marketplace TOS acknowledgement", panelColor, textColor, 42).apply {
            setOnClickListener {
                val localAccepted = getSharedPreferences("rustite_marketplace_terms", MODE_PRIVATE)
                    .getBoolean(MARKETPLACE_TOS_LOCAL_ACK_KEY, false)
                val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
                val localLine = "Local acknowledgement: " + if (localAccepted) "RECORDED" else "NOT RECORDED"
                if (user == null) {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Marketplace TOS status")
                        .setMessage(localLine + "\nCloud status: no signed-in account")
                        .setPositiveButton("OK", null).show()
                } else {
                    com.google.firebase.firestore.FirebaseFirestore.getInstance()
                        .collection("rustiteUsers").document(user.uid).get()
                        .addOnSuccessListener { snapshot ->
                            val cloudAccepted = isCurrentMarketplaceTermsAcknowledgement(
                                acknowledged = snapshot.getBoolean("marketplaceTosAcknowledged"),
                                version = snapshot.getLong("marketplaceTosVersion"),
                                hasServerTimestamp = snapshot.getTimestamp("marketplaceTosAcknowledgedAt") != null
                            )
                            val pending = getSharedPreferences("rustite_marketplace_terms", MODE_PRIVATE)
                                .getBoolean("cloud_pending", false)
                            android.app.AlertDialog.Builder(this@MainActivity)
                                .setTitle("Marketplace TOS status")
                                .setMessage(localLine + "\nFirestore acknowledgement: " +
                                    (if (cloudAccepted) "RECORDED" else "NOT RECORDED") +
                                    "\nPending cloud sync: " + pending)
                                .setPositiveButton("OK", null).show()
                        }
                        .addOnFailureListener { error ->
                            android.app.AlertDialog.Builder(this@MainActivity)
                                .setTitle("Marketplace TOS status")
                                .setMessage(localLine + "\nFirestore status unavailable: " + (error.localizedMessage ?: "offline"))
                                .setPositiveButton("OK", null).show()
                        }
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(8) })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val copy = makeButton("Copy logs", accentColor, Color.WHITE, 44)
        val clear = makeButton("Clear logs", panelColor, textColor, 44)
        actions.addView(copy, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(6) })
        actions.addView(clear, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(6) })
        screen.addView(actions)
        val devControls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        devControls.addView(makeButton("Clear web cache", panelColor, textColor, 44).apply {
            setOnClickListener { if (::browser.isInitialized) browser.clearCache(); Toast.makeText(this@MainActivity, "Web cache cleared.", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(5) })
        devControls.addView(makeButton("Reload page", panelColor, textColor, 44).apply {
            setOnClickListener { if (::browser.isInitialized) browser.loadUrl(browser.url ?: HOME_URL) }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(5) })
        screen.addView(devControls, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        screen.addView(makeButton("Inspect app storage (no data changed)", panelColor, textColor, 44).apply {
            setOnClickListener { showStorageReport() }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        screen.addView(TextView(this).apply {
            text = "ACTION SIMULATOR · SAFE DRY RUNS"
            textSize = 12f; setTextColor(accentColor); typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, dp(14), 0, dp(6))
        })
        screen.addView(makeButton("Simulate duplicate installer event", panelColor, textColor, 44).apply {
            setOnClickListener {
                recordDevError("SIMULATION · Updater", "Duplicate completion event simulated. The consumed pending ID should reject it without opening another installer.")
                Toast.makeText(this@MainActivity, "Simulation recorded in logs.", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
        screen.addView(makeButton("Reset updater tracking", panelColor, textColor, 44).apply {
            setOnClickListener {
                val oldId = pendingUpdateDownloadId
                pendingUpdateDownloadId = -1L
                recordDevError("SIMULATION · Updater", "In-memory pending download tracking reset from " + oldId + " to -1. Existing system downloads/installers are not cancelled.")
                Toast.makeText(this@MainActivity, "Updater tracking reset.", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
        screen.addView(makeButton("Simulate WebView load error", panelColor, textColor, 44).apply {
            setOnClickListener {
                recordDevError("SIMULATION · WebView", "Synthetic page-load error recorded; no actual request was interrupted.")
                Toast.makeText(this@MainActivity, "Synthetic error recorded.", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
        val eventToggle = android.widget.Switch(this).apply {
            text = "Log app and browser events (INFO)"; setTextColor(textColor)
            isChecked = getSharedPreferences("rustite_dev_console", MODE_PRIVATE).getBoolean("event_logging", true)
            setOnCheckedChangeListener { _, enabled ->
                getSharedPreferences("rustite_dev_console", MODE_PRIVATE).edit().putBoolean("event_logging", enabled).apply()
                recordDevLog("INFO", "Developer console", "Event logging " + if (enabled) "enabled" else "disabled", null)
            }
        }
        screen.addView(eventToggle)
        val debugToggle = android.widget.Switch(this).apply {
            text = "Allow WebView remote debugging"
            setTextColor(textColor)
            val isDebuggableBuild =
                (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            isChecked = isDebuggableBuild &&
                getSharedPreferences("rustite_dev_console", MODE_PRIVATE).getBoolean("web_debugging", false)
            setOnCheckedChangeListener { _, enabled ->
                val allowed = isDebuggableBuild && enabled
                getSharedPreferences("rustite_dev_console", MODE_PRIVATE).edit()
                    .putBoolean("web_debugging", allowed).apply()
                WebView.setWebContentsDebuggingEnabled(allowed)
                if (!isDebuggableBuild && enabled) {
                    isChecked = false
                    Toast.makeText(this@MainActivity, "WebView remote debugging is available only in debug builds.", Toast.LENGTH_LONG).show()
                }
            }
        }
        screen.addView(debugToggle)
        val filterField = EditText(this).apply {
            hint = "Search source, message, exception, or stack trace"
            setSingleLine(true)
            setTextColor(textColor); setHintTextColor(mutedColor)
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(panelColor, 12)
        }
        screen.addView(filterField, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(8) })
        val levelFilter = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("ALL LEVELS", "ERROR", "FATAL", "WARN", "INFO"))
        }
        screen.addView(levelFilter, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(4) })
        val body = TextView(this).apply { textSize = 12f; setTextColor(textColor); typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(dp(12), dp(12), dp(12), dp(12)); background = rounded(panelColor, 12) }
        fun readLogs(): String {
            val logs = try { org.json.JSONArray(getSharedPreferences("rustite_dev_console", MODE_PRIVATE).getString("entries", "[]") ?: "[]") } catch (_: Exception) { org.json.JSONArray() }
            val query = filterField.text.toString().trim()
            val selectedLevel = levelFilter.selectedItem?.toString().orEmpty()
            val matches = (0 until logs.length()).mapNotNull { logs.optJSONObject(it) }
                .filter { item ->
                    val levelMatches = selectedLevel == "ALL LEVELS" || item.optString("level", "ERROR").equals(selectedLevel, true)
                    val searchable = item.optString("time") + " " + item.optString("level") + " " + item.optString("source") + " " + item.optString("detail")
                    levelMatches && (query.isBlank() || searchable.contains(query, ignoreCase = true))
                }
            if (matches.isEmpty()) return if (logs.length() == 0) "No diagnostic entries yet. Captured errors will appear here." else "No entries match the current filters."
            return matches.joinToString("\n\n") { item ->
                "[" + item.optString("time") + "] [" + item.optString("level", "ERROR") + "] " + item.optString("source") + "\n" + item.optString("detail")
            }
        }
        body.text = readLogs()
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = true; addView(body) }
        val refreshLogs = { body.text = readLogs() }
        filterField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshLogs() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        levelFilter.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { refreshLogs() }
        }
        screen.addView(makeButton("Refresh log view", panelColor, textColor, 38).apply {
            setOnClickListener { refreshLogs(); scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }
        }, LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(6) })
        screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        copy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Rustite diagnostic logs", readLogs()).apply {
                if (Build.VERSION.SDK_INT >= 33) description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            })
            uiHandler.postDelayed({
                val current = clipboard.primaryClip
                if (current?.description?.label == "Rustite diagnostic logs") {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip()
                    else clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", ""))
                }
            }, 30_000)
            Toast.makeText(this, "Diagnostic logs copied. Clipboard clears after 30 seconds.", Toast.LENGTH_SHORT).show()
        }
        clear.setOnClickListener {
            android.app.AlertDialog.Builder(this).setTitle("Clear developer logs?").setMessage("This removes diagnostic history stored on this device.")
                .setNegativeButton("Cancel", null).setPositiveButton("Clear") { _, _ -> getSharedPreferences("rustite_dev_console", MODE_PRIVATE).edit().clear().apply(); body.text = readLogs() }.show()
        }
        setContentView(screen)
    }

    private fun openSecureDnsSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(this, "Android Private DNS requires Android 9 or newer.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivity(Intent("android.settings.PRIVATE_DNS_SETTINGS"))
        } catch (_: Exception) {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                Toast.makeText(this, "Open Network settings, then choose Private DNS.", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open Android Private DNS settings.", Toast.LENGTH_LONG).show()
            }
        }
    }


    /** Offer a domain-matched credential only after a user-visible confirmation. */
    private fun styleRustiteDialog(dialog: android.app.AlertDialog) {
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(Color.rgb(17, 17, 21)); cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Color.rgb(125, 27, 43))
        })
        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(textColor)
        listOf(android.app.AlertDialog.BUTTON_POSITIVE, android.app.AlertDialog.BUTTON_NEGATIVE,
            android.app.AlertDialog.BUTTON_NEUTRAL).forEach { which ->
            dialog.getButton(which)?.setTextColor(if (which == android.app.AlertDialog.BUTTON_POSITIVE) accentColor else mutedColor)
        }
    }

    private fun showAccountScreen() {
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(backgroundColor)
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(makeButton("‹", panelColor, textColor, 44).apply {
            contentDescription = "Back to browser"
            setOnClickListener { restoreBrowserScreen() }
        })
        top.addView(TextView(this).apply {
            text = "  RUSTITE ACCOUNT"; textSize = 19f; setTextColor(textColor)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        screen.addView(top, LinearLayout.LayoutParams(-1, dp(54)))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(18))
            background = rounded(panelColor, 18)
        }
        val status = TextView(this).apply {
            textSize = 13f; setTextColor(accentColor); typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val description = TextView(this).apply {            text = "Create or sign in to your Rustite account with your email and password. Email verification is required for cloud sync. Manage your account and sync tabs, bookmarks, and settings. Website passwords are never synced."
            textSize = 14f; setTextColor(textColor); setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(0, dp(12), 0, dp(16))
        }
        card.addView(status)
        card.addView(description)
        val authButtons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val register = makeButton("Create account with email", backgroundColor, textColor, 50)
        val signIn = makeButton("Sign in with email", backgroundColor, textColor, 50)
        val verify = makeButton("Resend verification email", backgroundColor, textColor, 50)
        val forgotPassword = makeButton("Forgot password?", backgroundColor, textColor, 50)
        val syncNow = makeButton("Sync tabs, bookmarks & settings", accentColor, Color.WHITE, 50)
        val relaySend = makeButton("Send current page to my devices", backgroundColor, textColor, 50)
        val relayInbox = makeButton("Open Rustite Relay inbox", backgroundColor, textColor, 50)
        val signOut = makeButton("Sign out", backgroundColor, textColor, 50)
        authButtons.addView(register, LinearLayout.LayoutParams(-1, dp(50)))
        authButtons.addView(signIn, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        authButtons.addView(forgotPassword, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        authButtons.addView(verify, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        authButtons.addView(syncNow, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        authButtons.addView(relaySend, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        authButtons.addView(relayInbox, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        authButtons.addView(signOut, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        card.addView(authButtons)
        screen.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })

        fun authOrExplain(): com.google.firebase.auth.FirebaseAuth? = try {
            com.google.firebase.auth.FirebaseAuth.getInstance()
        } catch (_: Exception) {
            Toast.makeText(this, "Firebase is not configured yet. Add your Rustite Firebase app config to enable accounts.", Toast.LENGTH_LONG).show()
            null
        }
        fun renderAccountStatus() {
            val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
            status.text = when {
                user == null -> "SIGNED OUT"
                user.isEmailVerified -> "SIGNED IN · ${user.email ?: "EMAIL ACCOUNT"}"
                else -> "SIGNED IN · EMAIL NOT VERIFIED"
            }
            register.isEnabled = user == null
            signIn.isEnabled = user == null
            forgotPassword.isEnabled = user == null
            verify.isEnabled = user != null && !user.isEmailVerified
            signOut.isEnabled = user != null
            relaySend.isEnabled = user != null && user.isEmailVerified
            relayInbox.isEnabled = user != null && user.isEmailVerified
            relaySend.alpha = if (relaySend.isEnabled) 1f else 0.45f
            relayInbox.alpha = if (relayInbox.isEnabled) 1f else 0.45f
            register.alpha = if (register.isEnabled) 1f else 0.45f
            signIn.alpha = if (signIn.isEnabled) 1f else 0.45f
            forgotPassword.alpha = if (forgotPassword.isEnabled) 1f else 0.45f
            verify.alpha = if (verify.isEnabled) 1f else 0.45f
            signOut.alpha = if (signOut.isEnabled) 1f else 0.45f
        }
        fun refresh() {
            val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
            if (user == null) {
                renderAccountStatus()
                return
            }
            // Email verification happens outside Rustite. Reload the Firebase user
            // so isEmailVerified reflects the server's latest account state.
            user.reload().addOnCompleteListener { renderAccountStatus() }
        }
        accountStatusRefresh = { refresh() }
        fun credentialsDialog(create: Boolean) {
            val auth = authOrExplain() ?: return
            val fields = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
            }
            val email = EditText(this).apply {
                hint = "Email address"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            }
            val password = EditText(this).apply {
                hint = "Password (at least 6 characters)"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            fields.addView(email)
            fields.addView(password)
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle(if (create) "Create Rustite account" else "Sign in to Rustite")
                .setView(fields)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(if (create) "Create" else "Sign in", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val mail = email.text.toString().trim()
                    val pass = password.text.toString()
                    if (!android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches() || pass.length < 8) {
                        Toast.makeText(this, "Enter a valid email and a password of at least 8 characters.", Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    val task = if (create) auth.createUserWithEmailAndPassword(mail, pass)
                               else auth.signInWithEmailAndPassword(mail, pass)
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    task.addOnCompleteListener { result ->
                        dialog.dismiss()
                        if (result.isSuccessful) {
                            val user = auth.currentUser
                            if (create && user != null) {
                                user.sendEmailVerification().addOnCompleteListener { sent ->
                                    Toast.makeText(this, if (sent.isSuccessful) "Account created. Check your email to verify it." else "Account created; sign in and request verification again.", Toast.LENGTH_LONG).show()
                                    refresh()
                                }
                            } else {
                                Toast.makeText(this, if (user?.isEmailVerified == true) "Signed in successfully." else "Signed in. Please verify your email.", Toast.LENGTH_LONG).show()
                                refresh()
                            }
                        } else {
                            Toast.makeText(this, result.exception?.localizedMessage ?: "Authentication failed.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            dialog.show()
            styleRustiteDialog(dialog)
            email.setTextColor(textColor); email.setHintTextColor(mutedColor)
            password.setTextColor(textColor); password.setHintTextColor(mutedColor)
        }
        register.setOnClickListener { credentialsDialog(true) }
        signIn.setOnClickListener { credentialsDialog(false) }
        forgotPassword.setOnClickListener { showPasswordResetFlow() }
        verify.setOnClickListener {
            val auth = authOrExplain() ?: return@setOnClickListener
            auth.currentUser?.sendEmailVerification()?.addOnCompleteListener { task ->
                Toast.makeText(this, if (task.isSuccessful) "Verification email sent." else task.exception?.localizedMessage ?: "Could not send verification email.", Toast.LENGTH_LONG).show()
            }
        }
        syncNow.isEnabled = !settingsOnlyMode
        syncNow.alpha = if (syncNow.isEnabled) 1f else 0.45f
        syncNow.setOnClickListener { showCloudSyncChoices() }
        relaySend.isEnabled = relaySend.isEnabled && !settingsOnlyMode
        relaySend.alpha = if (relaySend.isEnabled) 1f else 0.45f
        relaySend.setOnClickListener {
            if (settingsOnlyMode) {
                Toast.makeText(this, "Open browser mode to send the current page.", Toast.LENGTH_SHORT).show()
            } else {
                restoreBrowserScreen()
                sendCurrentPageToRelay()
            }
        }
        relayInbox.setOnClickListener { showRelayInbox() }
        signOut.setOnClickListener {
            cloudSyncEnabled = false
            authOrExplain()?.signOut()
            refresh()
            Toast.makeText(this, "Signed out of Rustite.", Toast.LENGTH_SHORT).show()

        }
        val note = TextView(this).apply {
            text = "Sign-in is optional. Sync requires Firestore to be enabled in Firebase. Rustite Relay sends pages to the inbox shared by your own signed-in devices. Website passwords are stored separately in the encrypted on-device Password Manager."
            textSize = 12f; setTextColor(mutedColor); setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(4), dp(16), dp(4), 0)
        }
        screen.addView(note)
        setContentView(screen)
        refresh()
    }



    private fun showPasswordResetFlow() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val email = EditText(this).apply {
            hint = "Account email address"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        fields.addView(email)
        val requestDialog = android.app.AlertDialog.Builder(this)
            .setTitle("Forgot Rustite password?")
            .setMessage("We'll email a six-digit temporary code if a verified Rustite email account exists.")
            .setView(fields)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send code", null)
            .create()
        requestDialog.setOnShowListener {
            requestDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val mail = email.text.toString().trim()
                if (!android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches()) {
                    email.error = "Enter a valid email address"
                    return@setOnClickListener
                }
                val sendButton = requestDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                sendButton.isEnabled = false
                com.google.firebase.functions.FirebaseFunctions.getInstance("us-central1")
                    .getHttpsCallable("requestPasswordResetCode")
                    .call(hashMapOf("email" to mail))
                    .addOnSuccessListener {
                        requestDialog.dismiss()
                        showPasswordResetCodeDialog(mail)
                    }
                    .addOnFailureListener { error ->
                        sendButton.isEnabled = true
                        recordDevError("Password reset", "Could not request reset code", error)
                        android.widget.Toast.makeText(
                            this,
                            "Could not request a reset code right now. Check your connection and try again.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
            }
        }
        requestDialog.show()
    }

    private fun showPasswordResetCodeDialog(email: String) {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val code = EditText(this).apply {
            hint = "6-digit email code"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
        }
        val newPassword = EditText(this).apply {
            hint = "New password (at least 8 characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val confirmPassword = EditText(this).apply {
            hint = "Confirm new password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        fields.addView(code)
        fields.addView(newPassword)
        fields.addView(confirmPassword)
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Verify your email")
            .setMessage("Enter the code sent to $email. It expires in 10 minutes.")
            .setView(fields)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Reset password", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val enteredCode = code.text.toString().trim()
                val password = newPassword.text.toString()
                if (!enteredCode.matches(Regex("\\d{6}"))) {
                    code.error = "Enter the six-digit code"
                    return@setOnClickListener
                }
                if (password.length < 8 || password.length > 128) {
                    newPassword.error = "Use 8 to 128 characters"
                    return@setOnClickListener
                }
                if (password != confirmPassword.text.toString()) {
                    confirmPassword.error = "Passwords do not match"
                    return@setOnClickListener
                }
                val resetButton = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                resetButton.isEnabled = false
                com.google.firebase.functions.FirebaseFunctions.getInstance("us-central1")
                    .getHttpsCallable("verifyPasswordResetCode")
                    .call(hashMapOf("email" to email, "code" to enteredCode, "newPassword" to password))
                    .addOnSuccessListener {
                        try {
                            com.google.firebase.auth.FirebaseAuth.getInstance().signOut()
                        } catch (_: Exception) { }
                        dialog.dismiss()
                        android.app.AlertDialog.Builder(this)
                            .setTitle("Password updated")
                            .setMessage("Your Rustite password has been changed. You can now sign in with your new password.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                    .addOnFailureListener { error ->
                        resetButton.isEnabled = true
                        recordDevError("Password reset", "Code verification or password update failed", error)
                        val message = (error as? com.google.firebase.functions.FirebaseFunctionsException)
                            ?.message ?: "The code could not be verified. Check it or request a new one."
                        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
                    }
            }
        }
        dialog.show()
    }

    private fun addCurrentBookmark() {
        val url = normalizedTabUrl(browser.url)
        if (url == "rustite://home") {
            Toast.makeText(this, "Open a website before bookmarking it.", Toast.LENGTH_SHORT).show()
            return
        }
        val list = try { org.json.JSONArray(prefs.getString("bookmarks", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        for (i in 0 until list.length()) if (list.optJSONObject(i)?.optString("url") == url) {
            Toast.makeText(this, "Already bookmarked.", Toast.LENGTH_SHORT).show(); return
        }
        list.put(org.json.JSONObject().put("url", url).put("title", tabs.getOrNull(activeTab)?.title ?: url))
        prefs.edit().putString("bookmarks", list.toString()).apply()
        if (cloudSyncEnabled) scheduleCloudSync()
        Toast.makeText(this, "Bookmark saved.", Toast.LENGTH_SHORT).show()
    }

    private fun showBookmarks() {
        val list = try {
            org.json.JSONArray(prefs.getString("bookmarks", "[]"))
        } catch (_: Exception) {
            org.json.JSONArray()
        }
        if (list.length() == 0) {
            Toast.makeText(this, "No saved bookmarks yet.", Toast.LENGTH_SHORT).show()
            return
        }

        val titles = Array(list.length()) { index ->
            val item = list.optJSONObject(index)
            item?.optString("title")?.takeIf { it.isNotBlank() } ?: item?.optString("url") ?: "Saved page"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Bookmarks · ${list.length()}")
            .setItems(titles) { parentDialog, index ->
                val item = list.optJSONObject(index) ?: return@setItems
                val url = item.optString("url")
                val title = item.optString("title", "Saved page")
                val actions = arrayOf("Open", "Rename", "Share", "Delete")
                android.app.AlertDialog.Builder(this)
                    .setTitle(title)
                    .setItems(actions) { _, action ->
                        when (action) {
                            0 -> {
                                if (url.startsWith("https://") || url.startsWith("http://")) navigate(url)
                                else Toast.makeText(this, "This bookmark has an invalid address.", Toast.LENGTH_SHORT).show()
                            }
                            1 -> {
                                val input = EditText(this).apply {
                                    setSingleLine(true)
                                    setText(title)
                                    selectAll()
                                    hint = "Bookmark name"
                                }
                                android.app.AlertDialog.Builder(this)
                                    .setTitle("Rename bookmark")
                                    .setView(input)
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Save") { _, _ ->
                                        val updatedTitle = input.text.toString().trim().take(80)
                                        if (updatedTitle.isBlank()) {
                                            Toast.makeText(this, "Bookmark name cannot be empty.", Toast.LENGTH_SHORT).show()
                                        } else {
                                            item.put("title", updatedTitle)
                                            prefs.edit().putString("bookmarks", list.toString()).apply()
                                            if (cloudSyncEnabled) scheduleCloudSync()
                                            Toast.makeText(this, "Bookmark renamed.", Toast.LENGTH_SHORT).show()
                                            parentDialog.dismiss()
                                            showBookmarks()
                                        }
                                    }
                                    .show()
                            }
                            2 -> {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, title)
                                    putExtra(Intent.EXTRA_TEXT, url)
                                }
                                startActivity(Intent.createChooser(share, "Share bookmark"))
                            }
                            3 -> {
                                android.app.AlertDialog.Builder(this)
                                    .setTitle("Delete bookmark?")
                                    .setMessage(title)
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Delete") { _, _ ->
                                        val updated = org.json.JSONArray()
                                        for (i in 0 until list.length()) {
                                            if (i != index) updated.put(list.get(i))
                                        }
                                        prefs.edit().putString("bookmarks", updated.toString()).apply()
                                        if (cloudSyncEnabled) scheduleCloudSync()
                                        Toast.makeText(this, "Bookmark deleted.", Toast.LENGTH_SHORT).show()
                                        parentDialog.dismiss()
                                        if (updated.length() == 0) {
                                            Toast.makeText(this, "No saved bookmarks left.", Toast.LENGTH_SHORT).show()
                                        } else {
                                            showBookmarks()
                                        }
                                    }
                                    .show()
                            }
                        }
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setNegativeButton("Done", null)
            .show()
    }


    /**
     * Rustite Relay shares page links with the owner's other signed-in devices.
     * The inbox is private to the Firebase account and is never publicly listed.
     */
    private fun relayInboxCollection() =
        com.google.firebase.firestore.FirebaseFirestore.getInstance()
            .collection("rustiteUsers")
            .document(com.google.firebase.auth.FirebaseAuth.getInstance().currentUser!!.uid)
            .collection("relayInbox")

    private fun sendCurrentPageToRelay() {
        val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || !user.isEmailVerified) {
            Toast.makeText(this, "Sign in and verify your email to use Rustite Relay.", Toast.LENGTH_LONG).show()
            return
        }
        val url = browser.url.orEmpty()
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            Toast.makeText(this, "Open a website before sending it to your devices.", Toast.LENGTH_SHORT).show()
            return
        }
        if (url.length > 2048) {
            Toast.makeText(this, "This page link is too long to send through Relay.", Toast.LENGTH_LONG).show()
            return
        }
        val title = tabs.getOrNull(activeTab)?.title?.take(160)?.ifBlank { url } ?: url
        android.app.AlertDialog.Builder(this)
            .setTitle("Send to your devices?")
            .setMessage("$title\n\n$url\n\nThis link will appear in the Relay inbox on devices signed in to ${user.email ?: "this account"}. Check the URL first: it may contain private information.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send page") { _, _ ->
                val payload = hashMapOf<String, Any>(
                    "title" to title,
                    "url" to url,
                    "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                )
                try {
                    relayInboxCollection().add(payload)
                        .addOnSuccessListener {
                            Toast.makeText(this, "Sent to your Rustite Relay inbox.", Toast.LENGTH_LONG).show()
                        }
                        .addOnFailureListener { error ->
                            recordDevError("Rustite Relay", "Could not send page to the account inbox.", error)
                            Toast.makeText(this, "Relay send failed. Check your connection and Firestore rules.", Toast.LENGTH_LONG).show()
                        }
                } catch (error: Exception) {
                    recordDevError("Rustite Relay", "Relay is unavailable.", error)
                    Toast.makeText(this, "Rustite Relay is unavailable right now.", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun showRelayInbox() {
        val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || !user.isEmailVerified) {
            Toast.makeText(this, "Sign in and verify your email to open Rustite Relay.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            relayInboxCollection()
                .orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
                .limit(50)
                .get()
                .addOnSuccessListener { snapshot ->
                    val items = snapshot.documents
                    if (items.isEmpty()) {
                        Toast.makeText(this, "Your Relay inbox is empty. Send a page from another device first.", Toast.LENGTH_LONG).show()
                        return@addOnSuccessListener
                    }
                    val labels = items.map { document ->
                        val title = document.getString("title").orEmpty().ifBlank { "Saved page" }
                        val url = document.getString("url").orEmpty()
                        val host = try { Uri.parse(url).host.orEmpty() } catch (_: Exception) { "" }
                        if (host.isBlank()) title else "$title\n$host"
                    }.toTypedArray()
                    android.app.AlertDialog.Builder(this)
                        .setTitle("RUSTITE RELAY · ${items.size} PAGES")
                        .setItems(labels) { _, index ->
                            val item = items[index]
                            val url = item.getString("url").orEmpty()
                            val actions = arrayOf("Open page", "Remove from inbox")
                            android.app.AlertDialog.Builder(this)
                                .setTitle(item.getString("title") ?: "Relayed page")
                                .setItems(actions) { _, action ->
                                    if (action == 0) {
                                        restoreBrowserScreen()
                                        if (url.startsWith("https://") || url.startsWith("http://")) navigate(url)
                                        else Toast.makeText(this, "This Relay item has an invalid link.", Toast.LENGTH_SHORT).show()
                                    } else {
                                        item.reference.delete()
                                            .addOnSuccessListener { Toast.makeText(this, "Removed from Relay inbox on your devices.", Toast.LENGTH_SHORT).show() }
                                            .addOnFailureListener {
                                                Toast.makeText(this, "Could not remove this Relay item.", Toast.LENGTH_LONG).show()
                                            }
                                    }
                                }
                                .setNegativeButton("Back", null)
                                .show()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
                .addOnFailureListener { error ->
                    recordDevError("Rustite Relay", "Could not load Relay inbox.", error)
                    Toast.makeText(this, "Could not load Relay inbox. Check your connection and Firestore rules.", Toast.LENGTH_LONG).show()
                }
        } catch (error: Exception) {
            recordDevError("Rustite Relay", "Relay inbox is unavailable.", error)
            Toast.makeText(this, "Rustite Relay is unavailable right now.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showCloudSyncChoices() {
        val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || !user.isEmailVerified) {
            Toast.makeText(this, "Sign in and verify your email before syncing.", Toast.LENGTH_LONG).show(); return
        }
        val choices = arrayOf("Upload this device to cloud", "Restore cloud data to this device")
        android.app.AlertDialog.Builder(this).setTitle("Rustite cloud sync").setItems(choices) { _, choice ->
            if (choice == 0) uploadCloudData() else restoreCloudData()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun cloudPayload(): Map<String, Any> {
        val settings = org.json.JSONObject()
        listOf("brightness", "search_engine", "javascript", "desktop", "tabs_visible").forEach { key ->
            if (prefs.contains(key)) settings.put(key, prefs.all[key])
        }
        return mapOf(
            "session_tabs" to (browserSessionPrefs.getString("session_tabs", "[]") ?: "[]"),
            "session_active_tab" to browserSessionPrefs.getInt("session_active_tab", 0),
            "bookmarks" to (prefs.getString("bookmarks", "[]") ?: "[]"),
            "settings_json" to settings.toString(),
            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
        )
    }

    private fun cloudDocument() = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        .collection("rustiteUsers").document(com.google.firebase.auth.FirebaseAuth.getInstance().currentUser!!.uid)

    private fun uploadCloudData(showMessage: Boolean = true) {
        try {
            cloudDocument().set(cloudPayload(), com.google.firebase.firestore.SetOptions.merge()).addOnSuccessListener {
                prefs.edit().putBoolean("cloud_sync_enabled", true).apply()
                cloudSyncEnabled = true
                if (showMessage) Toast.makeText(this, "Rustite data uploaded. Sync is enabled on this device.", Toast.LENGTH_LONG).show()
            }.addOnFailureListener { error ->
                if (showMessage) Toast.makeText(this, "Cloud upload failed: ${error.localizedMessage ?: "check Firestore setup"}", Toast.LENGTH_LONG).show()
            }
        } catch (error: Exception) {
            if (showMessage) Toast.makeText(this, "Cloud sync unavailable: ${error.localizedMessage ?: "Firebase setup needed"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun restoreCloudData() {
        try {
            cloudDocument().get().addOnSuccessListener { document ->
                if (!document.exists()) {
                    Toast.makeText(this, "No cloud backup exists yet. Choose Upload this device first.", Toast.LENGTH_LONG).show(); return@addOnSuccessListener
                }
                browserSessionPrefs.edit()
                    .putString("session_tabs", document.getString("session_tabs") ?: "[]")
                    .putInt("session_active_tab", (document.getLong("session_active_tab") ?: 0L).toInt())
                    .apply()
                prefs.edit()
                    .putString("bookmarks", document.getString("bookmarks") ?: "[]")
                    .apply()
                try {
                    val settings = org.json.JSONObject(document.getString("settings_json") ?: "{}")
                    val edit = prefs.edit()
                    listOf("brightness", "search_engine", "javascript", "desktop", "tabs_visible").forEach { key ->
                        if (settings.has(key)) when (val value = settings.get(key)) {
                            is Boolean -> edit.putBoolean(key, value)
                            is Number -> edit.putFloat(key, value.toFloat())
                            is String -> edit.putString(key, value)
                        }
                    }
                    edit.putBoolean("cloud_sync_enabled", true).apply()
                } catch (_: Exception) { }
                cloudSyncEnabled = true
                restoreBrowserSession()
                if (tabs.isEmpty()) tabs.add(TabState())
                activeTab = activeTab.coerceIn(0, tabs.lastIndex)
                loadTabAt(activeTab)
                Toast.makeText(this, "Cloud data restored to this device.", Toast.LENGTH_LONG).show()
            }.addOnFailureListener { error ->
                Toast.makeText(this, "Cloud restore failed: ${error.localizedMessage ?: "check Firestore setup"}", Toast.LENGTH_LONG).show()
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Cloud sync unavailable: ${error.localizedMessage ?: "Firebase setup needed"}", Toast.LENGTH_LONG).show()
        }
    }

    private val cloudSyncHandler = Handler(Looper.getMainLooper())
    private val cloudSyncRunnable = Runnable { uploadCloudData(showMessage = false) }
    private fun scheduleCloudSync() {
        if (!cloudSyncEnabled) return
        val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || !user.isEmailVerified) return
        cloudSyncHandler.removeCallbacks(cloudSyncRunnable)
        cloudSyncHandler.postDelayed(cloudSyncRunnable, 10000)
    }

    private fun restoreBrowserScreen() {
        accountStatusRefresh = null
        if (settingsOnlyMode) finish() else setContentView(browserRoot)
    }


    private fun showBrowserUnlockScreen() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(28), dp(28), dp(28), dp(28)); setBackgroundColor(backgroundColor) }
        layout.addView(TextView(this).apply { text = "RUSTITE LOCKED"; textSize = 23f; setTextColor(accentColor); gravity = Gravity.CENTER })
        layout.addView(TextView(this).apply { text = "Enter your local browser password to continue."; textSize = 14f; setTextColor(mutedColor); gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(20)) })
        val field = EditText(this).apply { hint = "Browser password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD; setTextColor(textColor); setHintTextColor(mutedColor); background = rounded(panelColor, 12); setPadding(dp(14), dp(12), dp(14), dp(12)) }
        val unlock = makeButton("Unlock browser", accentColor, Color.WHITE, 50)
        layout.addView(field, LinearLayout.LayoutParams(-1, dp(52)))
        layout.addView(unlock, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(12) })
        fun refreshLockout() {
            val until = prefs.getLong("browser_lock_until", 0L)
            val remaining = (until - System.currentTimeMillis()).coerceAtLeast(0L)
            unlock.isEnabled = remaining == 0L
            unlock.text = if (remaining > 0L) "Try again in ${((remaining + 999) / 1000)}s" else "Unlock browser"
            if (remaining > 0L) uiHandler.postDelayed({ if (!isFinishing && unlock.isAttachedToWindow) refreshLockout() }, 1000)
        }
        refreshLockout()
        unlock.setOnClickListener {
            val now = System.currentTimeMillis()
            if (prefs.getLong("browser_lock_until", 0L) > now) { refreshLockout(); return@setOnClickListener }
            unlock.isEnabled = false
            unlock.text = "Checking…"
            verifyBrowserPasswordAsync(field.text.toString()) { valid ->
                if (isFinishing) return@verifyBrowserPasswordAsync
                if (valid) {
                    prefs.edit().remove("browser_lock_failures").remove("browser_lock_until").apply()
                    RustiteLaunchGate.grant()
                    unlockedThisLaunch = true
                    intent.removeCategory(Intent.CATEGORY_LAUNCHER)
                    intent.action = "dev.rustite.UNLOCKED_GATEWAY"
                    setIntent(intent)
                    recreate()
                } else {
                    Toast.makeText(this, "Password didn't match.", Toast.LENGTH_SHORT).show()
                    field.text?.clear()
                    refreshLockout()
                }
            }
        }
        setContentView(layout)
    }

    private fun verifyBrowserPasswordAsync(candidate: String, callback: (Boolean) -> Unit) {
        // All password entry points share the same persisted lockout policy.
        if (browserPasswordVerificationInProgress ||
            prefs.getLong("browser_lock_until", 0L) > System.currentTimeMillis()) {
            callback(false)
            return
        }
        browserPasswordVerificationInProgress = true
        val savedSalt = prefs.getString("browser_lock_salt", "").orEmpty()
        val savedHash = prefs.getString("browser_lock_hash", "").orEmpty()
        val savedIterations = prefs.getInt("browser_lock_iterations", 120_000).coerceIn(10_000, 1_000_000)
        Thread {
            val valid = try {
                if (savedSalt.isBlank() || savedHash.isBlank()) false
                else {
                    val actual = android.util.Base64.decode(securePasswordHash(candidate, savedSalt, savedIterations), android.util.Base64.NO_WRAP)
                    val expected = android.util.Base64.decode(savedHash, android.util.Base64.NO_WRAP)
                    java.security.MessageDigest.isEqual(actual, expected)
                }
            } catch (_: Exception) { false }
            var upgradedCredentials: Pair<String, String>? = null
            var upgradeError: Exception? = null
            if (valid && savedIterations < browserLockCurrentIterations) {
                try {
                    val saltBytes = ByteArray(16)
                    java.security.SecureRandom().nextBytes(saltBytes)
                    val upgradedSalt = saltBytes.joinToString("") { "%02x".format(it) }
                    val upgradedHash = securePasswordHash(candidate, upgradedSalt, browserLockCurrentIterations)
                    upgradedCredentials = upgradedSalt to upgradedHash
                } catch (error: Exception) {
                    upgradeError = error
                }
            }
            runOnUiThread {
                browserPasswordVerificationInProgress = false
                if (valid) {
                    upgradedCredentials?.let { (salt, hash) ->
                        prefs.edit().putString("browser_lock_salt", salt)
                            .putString("browser_lock_hash", hash)
                            .putInt("browser_lock_iterations", browserLockCurrentIterations).apply()
                    }
                    upgradeError?.let { recordDevError("Browser Lock", "Could not upgrade the local password hash yet.", it) }
                    prefs.edit().remove("browser_lock_failures").remove("browser_lock_until").apply()
                } else {
                    val failures = (prefs.getInt("browser_lock_failures", 0) + 1).coerceAtMost(10)
                    val delay = if (failures < 3) 0L else
                        (30_000L * (1L shl (failures - 3).coerceAtMost(5))).coerceAtMost(15 * 60_000L)
                    prefs.edit().putInt("browser_lock_failures", failures)
                        .putLong("browser_lock_until", System.currentTimeMillis() + delay).apply()
                }
                callback(valid)
            }
        }.start()
    }

    private fun securePasswordHash(password: String, salt: String, iterations: Int = browserLockCurrentIterations): String {
        val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), salt.toByteArray(Charsets.UTF_8), iterations, 256)
        return try {
            val derived = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            android.util.Base64.encodeToString(derived, android.util.Base64.NO_WRAP)
        } finally { spec.clearPassword() }
    }

    private fun showBrowserPasswordSetup() {
        val currentHash = prefs.getString("browser_lock_hash", null)
        val currentInput = if (currentHash != null) EditText(this).apply {
            hint = "Current browser password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else null
        val input = EditText(this).apply {
            hint = "New password (at least 8 characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            if (currentInput != null) addView(currentInput, LinearLayout.LayoutParams(-1, dp(52)))
            addView(input, LinearLayout.LayoutParams(-1, dp(52)))
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(if (currentHash == null) "Set browser password" else "Change browser password")
            .setView(box).setNegativeButton("Cancel", null).setPositiveButton("Save", null)
            .setNeutralButton(if (currentHash == null) " " else "Remove lock", null).create()
        dialog.setOnShowListener {
            dialog.getButton(-1).setOnClickListener {
                val password = input.text.toString()
                if (password.length < 8) { input.error = "Use at least 8 characters"; return@setOnClickListener }
                fun savePassword() {
                    val saltBytes = ByteArray(16); java.security.SecureRandom().nextBytes(saltBytes)
                    val salt = saltBytes.joinToString("") { "%02x".format(it) }
                    Thread {
                        val hash = securePasswordHash(password, salt, browserLockCurrentIterations)
                        runOnUiThread {
                            if (isFinishing) return@runOnUiThread
                            prefs.edit().putString("browser_lock_salt", salt).putString("browser_lock_hash", hash)
                                .putInt("browser_lock_iterations", browserLockCurrentIterations)
                                .remove("browser_lock_failures").remove("browser_lock_until").apply()
                            Toast.makeText(this, "Browser password saved.", Toast.LENGTH_SHORT).show()
                            dialog.dismiss()
                        }
                    }.start()
                }
                if (currentHash == null) savePassword() else {
                    verifyBrowserPasswordAsync(currentInput?.text.toString()) { valid ->
                        if (valid) savePassword() else currentInput?.error = "Current password is incorrect"
                    }
                }
            }
            if (currentHash != null) dialog.getButton(-3).setOnClickListener {
                verifyBrowserPasswordAsync(currentInput?.text.toString()) { valid ->
                    if (valid) {
                        prefs.edit().remove("browser_lock_hash").remove("browser_lock_salt")
                            .remove("browser_lock_iterations").remove("browser_lock_failures").remove("browser_lock_until").apply()
                        Toast.makeText(this, "Browser lock removed.", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    } else currentInput?.error = "Current password is incorrect"
                }
            }
        }
        dialog.show()
    }

    private fun setLauncherCombination(nameIndex: Int, iconIndex: Int) {
        val selectedName = nameIndex.coerceIn(0, 2)
        val selectedIcon = iconIndex.coerceIn(0, 2)
        for (n in 0..2) for (i in 0..2) {
            val component = android.content.ComponentName(this, "dev.rustite.LauncherN${n}I${i}")
            packageManager.setComponentEnabledSetting(component, if (n == selectedName && i == selectedIcon) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, android.content.pm.PackageManager.DONT_KILL_APP)
        }
        prefs.edit().putInt("launcher_name_choice", selectedName).putInt("launcher_icon_choice", selectedIcon).apply()
    }

    private fun showIconChoices() {
        val labels = arrayOf("Classic red", "Flame", "Midnight")
        android.app.AlertDialog.Builder(this).setTitle("Launcher icon")
            .setSingleChoiceItems(labels, prefs.getInt("launcher_icon_choice", 0).coerceIn(0, 2)) { dialog, which ->
                setLauncherCombination(prefs.getInt("launcher_name_choice", 0), which)
                Toast.makeText(this, "Icon updated. Launcher refresh may take a moment.", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showAppNameChoices() {
        val labels = arrayOf("Rustite Browser", "Rustite", "Rustite Private")
        android.app.AlertDialog.Builder(this).setTitle("Launcher name")
            .setSingleChoiceItems(labels, prefs.getInt("launcher_name_choice", 0).coerceIn(0, 2)) { dialog, which ->
                setLauncherCombination(which, prefs.getInt("launcher_icon_choice", 0))
                Toast.makeText(this, "Launcher name updated. It may take a moment to refresh.", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun probeWebAuthnCapabilities() {
        if (!::browser.isInitialized) return
        val script = """
            (async () => {
              const pk = globalThis.PublicKeyCredential;
              const credentials = navigator.credentials;
              const result = {
                secureContext: globalThis.isSecureContext === true,
                publicKeyCredential: typeof pk === "function",
                credentialsGet: !!credentials && typeof credentials.get === "function",
                credentialsCreate: !!credentials && typeof credentials.create === "function",
                platformAvailabilityMethod: !!pk && typeof pk.isUserVerifyingPlatformAuthenticatorAvailable === "function",
                platformAuthenticatorAvailable: null,
                platformAvailabilityError: null
              };
              if (result.platformAvailabilityMethod) {
                try {
                  result.platformAuthenticatorAvailable =
                    await pk.isUserVerifyingPlatformAuthenticatorAvailable();
                } catch (error) {
                  result.platformAvailabilityError = error && error.name ? error.name : "Error";
                }
              }
              return result;
            })()
        """.trimIndent()
        browser.evaluateJavascript(script) { result ->
            runOnUiThread {
                recordDevEvent(
                    "WebAuthn",
                    "Page capability probe: " + (result ?: "no response from page bridge")
                )
            }
        }
    }

    private fun formatStorageBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        do {
            value /= 1024.0
            unit++
        } while (value >= 1024.0 && unit < units.lastIndex)
        return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
    }

    private fun directoryBytes(directory: java.io.File): Long {
        if (!directory.exists()) return 0L
        if (directory.isFile) return directory.length()
        return directory.listFiles()?.sumOf { child -> directoryBytes(child) } ?: 0L
    }

    private fun directoryBytesExcept(directory: java.io.File, excludedNames: Set<String>): Long {
        if (!directory.exists() || !directory.isDirectory) return 0L
        return directory.listFiles()
            ?.filterNot { it.name in excludedNames }
            ?.sumOf { child -> directoryBytes(child) } ?: 0L
    }

    private fun showStorageReport() {
        val measuring = android.app.AlertDialog.Builder(this)
            .setTitle("Rustite storage breakdown")
            .setMessage("Measuring storage directories…")
            .setNegativeButton("Close", null)
            .create()
        measuring.show()
        Thread {
            val report = try {
                RustiteStorageManager.measure(this)
            } catch (error: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || !measuring.isShowing) return@runOnUiThread
                measuring.dismiss()
                if (report == null) {
                    recordDevError("Storage", "Could not measure Rustite storage directories.")
                    android.app.AlertDialog.Builder(this)
                        .setTitle("Storage measurement unavailable")
                        .setMessage("Rustite could not measure its storage directories. No files were changed.")
                        .setPositiveButton("Close", null)
                        .show()
                    return@runOnUiThread
                }
                val message = buildString {
                    append("ANDROID CACHE DIRECTORIES\n")
                    append("Internal cache: ").append(formatStorageBytes(report.internalCacheBytes)).append('\n')
                    append("External cache: ").append(formatStorageBytes(report.externalCacheBytes)).append("\n\n")
                    append("BROWSER ENGINE DATA · COUNTED AS APP DATA\n")
                    append("GeckoView profile: ").append(formatStorageBytes(report.geckoProfileBytes)).append('\n')
                    append("Android WebView data: ").append(formatStorageBytes(report.webViewDataBytes)).append('\n')
                    append("WebView resource cache: ").append(formatStorageBytes(report.websiteResourceCacheBytes)).append("\n\n")
                    append("OTHER RUSTITE DATA\n")
                    append("Other app files: ").append(formatStorageBytes(report.otherFilesBytes)).append('\n')
                    append("Databases: ").append(formatStorageBytes(report.databaseBytes)).append('\n')
                    append("Shared preferences: ").append(formatStorageBytes(report.sharedPreferencesBytes))
                    append("\n\nMeasurements are read-only. WebView resource cache is included in WebView data. GeckoView and WebView profiles can contain persistent website data as well as engine resources, so their full directories must not be treated as disposable cache.")
                }
                recordDevEvent(
                    "Storage",
                    "Measured profile and app storage: Gecko=" + formatStorageBytes(report.geckoProfileBytes) +
                        ", WebView=" + formatStorageBytes(report.webViewDataBytes) +
                        ", internalCache=" + formatStorageBytes(report.internalCacheBytes)
                )
                android.app.AlertDialog.Builder(this)
                    .setTitle("Rustite storage breakdown")
                    .setMessage(message)
                    .setPositiveButton("Close", null)
                    .show()
            }
        }.start()
    }

    private fun requestWebAuthnActivity(pendingIntent: PendingIntent): GeckoResult<Intent> {
        recordDevEvent("WebAuthn", "GeckoView requested Android passkey activity")
        val result = GeckoResult<Intent>()
        if (isFinishing || isDestroyed) {
            result.completeExceptionally(IllegalStateException("Rustite is not available to handle the passkey request"))
            return result
        }
        pendingWebAuthnLaunches.addLast(PendingWebAuthnLaunch(pendingIntent, result))
        launchNextWebAuthnActivity()
        return result
    }

    private fun launchNextWebAuthnActivity() {
        if (activeWebAuthnResult != null || pendingWebAuthnLaunches.isEmpty() || isFinishing || isDestroyed) return
        val next = pendingWebAuthnLaunches.removeFirst()
        activeWebAuthnResult = next.result
        recordDevEvent("WebAuthn", "Launching Android passkey activity")
        try {
            webAuthnActivityLauncher.launch(
                IntentSenderRequest.Builder(next.pendingIntent.intentSender).build()
            )
        } catch (error: Exception) {
            recordDevLog("ERROR", "WebAuthn", "Could not launch Android passkey activity: " + error.javaClass.simpleName, error)
            activeWebAuthnResult = null
            next.result.completeExceptionally(error)
            launchNextWebAuthnActivity()
        }
    }

    private fun cancelPendingWebAuthnActivities() {
        val error = CancellationException("Rustite activity was closed during passkey authentication")
        activeWebAuthnResult?.completeExceptionally(error)
        activeWebAuthnResult = null
        while (pendingWebAuthnLaunches.isNotEmpty()) {
            pendingWebAuthnLaunches.removeFirst().result.completeExceptionally(error)
        }
    }

    private fun beginCustomShortcut() {
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, "Custom launcher shortcuts require Android 8 or newer.", Toast.LENGTH_LONG).show()
            return
        }
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(pick, 7401)
    }

    @Deprecated("Legacy activity result retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7401 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
        val name = EditText(this).apply { hint = "Shortcut name"; setText(prefs.getString("custom_shortcut_name", "Rustite")); setSingleLine(true) }
        android.app.AlertDialog.Builder(this).setTitle("Name your shortcut").setView(name)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ -> createCustomShortcut(uri, name.text.toString().trim().ifBlank { "Rustite" }) }.show()
    }

    private fun createCustomShortcut(uri: Uri, label: String) {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxDimension = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            val sample = Integer.highestOneBit((maxDimension / 256).coerceAtLeast(1))
            val bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: throw IllegalStateException("Image could not be opened")
            val iconBitmap = Bitmap.createScaledBitmap(bitmap, 192, 192, true)
            val shortcut = ShortcutInfo.Builder(this, "rustite_custom_" + java.lang.System.currentTimeMillis())
                .setShortLabel(label.take(25)).setLongLabel(label.take(60))
                .setIcon(Icon.createWithBitmap(iconBitmap))
                .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)).build()
            val manager = getSystemService(ShortcutManager::class.java)
            if (manager.isRequestPinShortcutSupported) {
                prefs.edit().putString("custom_shortcut_name", label).putString("custom_shortcut_image_uri", uri.toString()).apply()
                manager.requestPinShortcut(shortcut, null)
                Toast.makeText(this, "Shortcut request sent to your launcher.", Toast.LENGTH_LONG).show()
            } else Toast.makeText(this, "Your launcher does not support pinned shortcuts.", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Could not create shortcut: " + (error.localizedMessage ?: "image error"), Toast.LENGTH_LONG).show()
        }
    }

    private val accountmarkStore by lazy { AccountmarkStore(this) }
    private var accountmarkPromptedUrl = ""

    private fun showAccountmarkUnavailable(error: Exception) {
        Toast.makeText(
            this,
            error.message ?: "Accountmark is unavailable. Saved records have not been changed.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun showAccountmarkManager() {
        val entries = try {
            accountmarkStore.entries().toMutableList()
        } catch (error: AccountmarkStore.StoreException) {
            showAccountmarkUnavailable(error)
            return
        }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(4)) }
        val site = EditText(this).apply { hint = "Website (example.com or https://example.com)"; setSingleLine(true) }
        val user = EditText(this).apply { hint = "Username or email"; setSingleLine(true) }
        val pass = EditText(this).apply { hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD; setSingleLine(true) }
        panel.addView(site, LinearLayout.LayoutParams(-1, dp(50)))
        panel.addView(user, LinearLayout.LayoutParams(-1, dp(50)))
        panel.addView(pass, LinearLayout.LayoutParams(-1, dp(50)))
        val list = entries.map { it.site + " · " + it.username }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Accountmark · encrypted local logins")
            .setMessage("Add a login for a website. Rustite only offers it on a matching domain, and never syncs these records.")
            .setView(panel)
            .setPositiveButton("Save login") { _, _ ->
                val raw = site.text.toString().trim()
                val host = try { Uri.parse(if (raw.contains("://")) raw else "https://$raw").host?.lowercase()?.removePrefix("www.") } catch (_: Exception) { null }
                if (host.isNullOrBlank() || user.text.isBlank() || pass.text.isBlank()) {
                    Toast.makeText(this, "Enter a valid website, username and password.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                try {
                    val updated = accountmarkStore.entries().filterNot { it.site == host }.toMutableList()
                    updated.add(AccountmarkStore.Entry(host, user.text.toString(), pass.text.toString()))
                    accountmarkStore.save(updated)
                    Toast.makeText(this, "Accountmark saved securely on this device.", Toast.LENGTH_LONG).show()
                } catch (error: AccountmarkStore.StoreException) {
                    showAccountmarkUnavailable(error)
                }
            }
            .setNeutralButton(if (entries.isEmpty()) "Done" else "Manage saved") { _, _ -> if (entries.isNotEmpty()) showAccountmarkSavedEntries() }
            .setNegativeButton("Close", null).show()
    }

    private fun showAccountmarkSavedEntries() {
        val entries = try {
            accountmarkStore.entries()
        } catch (error: AccountmarkStore.StoreException) {
            showAccountmarkUnavailable(error)
            return
        }
        if (entries.isEmpty()) { Toast.makeText(this, "No Accountmark entries saved.", Toast.LENGTH_SHORT).show(); return }
        android.app.AlertDialog.Builder(this).setTitle("Saved Accountmarks")
            .setItems(entries.map { it.site + " · " + it.username }.toTypedArray()) { _, index ->
                val entry = entries[index]
                android.app.AlertDialog.Builder(this).setTitle(entry.site)
                    .setMessage("Username: " + entry.username + "\nPassword: stored encrypted")
                    .setPositiveButton("Delete") { _, _ ->
                        try {
                            accountmarkStore.save(entries.filterNot { it.site == entry.site })
                            Toast.makeText(this, "Entry deleted.", Toast.LENGTH_SHORT).show()
                        } catch (error: AccountmarkStore.StoreException) {
                            showAccountmarkUnavailable(error)
                        }
                    }
                    .setNegativeButton("Back") { _, _ -> showAccountmarkSavedEntries() }.show()
            }.setNegativeButton("Close", null).show()
    }

    private fun checkAccountmarkForPage(url: String?) {
        val page = try { Uri.parse(url ?: "") } catch (_: Exception) { return }
        if (!page.scheme.equals("https", ignoreCase = true)) return
        val host = page.host?.lowercase()?.removePrefix("www.").orEmpty()
        if (host.isBlank() || host == accountmarkPromptedUrl) return
        accountmarkPromptedUrl = host
        browser.evaluateJavascript("(function(){return !!document.querySelector('input[type=password]')})()") { result ->
            if (result != "true") return@evaluateJavascript
            // Exact-host matching avoids leaking credentials across multi-tenant subdomains.
            val matches = try {
                accountmarkStore.entries().filter { host == it.site.lowercase().removePrefix("www.") }
            } catch (error: AccountmarkStore.StoreException) {
                runOnUiThread { if (!isFinishing) showAccountmarkUnavailable(error) }
                return@evaluateJavascript
            }
            if (matches.isEmpty() || isFinishing) return@evaluateJavascript
            runOnUiThread {
                if (prefs.getString("browser_lock_hash", null).isNullOrBlank()) {
                    Toast.makeText(this, "Set a Rustite browser lock before using saved-password autofill.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val labels = matches.map { it.username }.toTypedArray()
                android.app.AlertDialog.Builder(this).setTitle("Accountmark found for $host")
                    .setMessage("Authenticate with your Rustite browser password before filling. Rustite will not submit the form.")
                    .setItems(labels) { _, which ->
                        val chosen = matches[which]
                        val prompt = EditText(this).apply {
                            hint = "Rustite browser password"
                            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                        }
                        android.app.AlertDialog.Builder(this).setTitle("Confirm saved-login access")
                            .setView(prompt).setNegativeButton("Cancel", null)
                            .setPositiveButton("Authenticate", null).create().also { authDialog ->
                                authDialog.setOnShowListener {
                                    authDialog.getButton(-1).setOnClickListener {
                                        verifyBrowserPasswordAsync(prompt.text.toString()) { valid ->
                                            if (!valid) {
                                                prompt.error = "Password incorrect"
                                            } else {
                                                authDialog.dismiss()
                                                val usernameJson = org.json.JSONObject.quote(chosen.username)
                                                val passwordJson = org.json.JSONObject.quote(chosen.password)
                                                val script = "(function(u,p){var a=document.querySelector('input[type=email],input[autocomplete=username],input[name*=user i],input[id*=user i]');var b=document.querySelector('input[type=password]');if(a){a.focus();a.value=u;a.dispatchEvent(new Event('input',{bubbles:true}));a.dispatchEvent(new Event('change',{bubbles:true}));}if(b){b.focus();b.value=p;b.dispatchEvent(new Event('input',{bubbles:true}));b.dispatchEvent(new Event('change',{bubbles:true}));}})($usernameJson,$passwordJson)"
                                                browser.evaluateJavascript(script, null)
                                            }
                                        }
                                    }
                                }
                                authDialog.show()
                            }
                    }.setNegativeButton("Not now", null).show()
            }
        }
    }

    private fun showTabGroups() {
        val names = tabs.map { it.group.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        val actions = arrayOf("Set group for current tab", "Open a tab from a group", "Clear group on current tab")
        android.app.AlertDialog.Builder(this).setTitle("Tab groups")
            .setItems(actions) { _, choice ->
                when (choice) {
                    0 -> {
                        val input = EditText(this).apply { hint = "Group name, e.g. Work or Study"; setText(tabs.getOrNull(activeTab)?.group.orEmpty()) }
                        android.app.AlertDialog.Builder(this).setTitle("Group this tab").setView(input)
                            .setPositiveButton("Save") { _, _ -> tabs[activeTab].group = input.text.toString().trim().take(32); saveBrowserSession(); refreshTabRail(); Toast.makeText(this, "Tab group updated.", Toast.LENGTH_SHORT).show() }
                            .setNegativeButton("Cancel", null).show()
                    }
                    1 -> if (names.isEmpty()) Toast.makeText(this, "Create a group by assigning one to a tab first.", Toast.LENGTH_LONG).show() else
                        android.app.AlertDialog.Builder(this).setTitle("Open group").setItems(names.toTypedArray()) { _, ix ->
                            val groupTabs = tabs.indices.filter { tabs[it].group == names[ix] }
                            if (groupTabs.isNotEmpty()) loadTabAt(groupTabs.first())
                            Toast.makeText(this, names[ix] + " · " + groupTabs.size + " tab(s)", Toast.LENGTH_SHORT).show()
                        }.show()
                    2 -> { tabs[activeTab].group = ""; saveBrowserSession(); refreshTabRail() }
                }
            }.show()
    }

    private fun toggleReaderMode() {
        if (!::browser.isInitialized || !browser.url.orEmpty().startsWith("http")) return
        val active = prefs.getBoolean("reader_mode_active", false)
        if (active) {
            prefs.edit().putBoolean("reader_mode_active", false).apply()
            browser.reload()
            return
        }
        val script = """(function(){var article=document.querySelector('article,main,[role=main]');var text=(article||document.body).innerText||'';if(text.trim().length<200)return false;var title=document.title;document.body.innerHTML='';var s=document.createElement('style');s.textContent='body{max-width:760px;margin:40px auto;padding:24px;background:#111;color:#eee;font:20px/1.8 Georgia,serif}h1{color:#e11f34}';document.head.appendChild(s);var h=document.createElement('h1');h.textContent=title;var p=document.createElement('p');p.textContent=text;document.body.appendChild(h);document.body.appendChild(p);return true})()"""
        browser.evaluateJavascript(script) { result ->
            if (result == "true") {
                prefs.edit().putBoolean("reader_mode_active", true).apply()
                Toast.makeText(this, "Reader mode on. Use the menu to exit.", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "Couldn't find readable article text on this page.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyToolbarVisibility() {
        if (!::bottomToolbar.isInitialized) return
        val controls = mapOf(
            "Back" to "toolbar_back", "Forward" to "toolbar_forward",
            "Home" to "toolbar_home", "Browser menu" to "toolbar_menu",
            "Site ad and tracker protection" to "toolbar_protection", "Fullscreen" to "toolbar_fullscreen"
        )
        for (index in 0 until bottomToolbar.childCount) {
            val view = bottomToolbar.getChildAt(index)
            val key = controls[view.contentDescription?.toString()] ?: continue
            view.visibility = if (prefs.getBoolean(key, true)) View.VISIBLE else View.GONE
        }
    }

    private fun showSiteControls() {
        val host = activePageHost
        if (host.isBlank()) { Toast.makeText(this, "Open a website to customize its permissions.", Toast.LENGTH_SHORT).show(); return }
        val all = try { org.json.JSONObject(prefs.getString("site_controls", "{}") ?: "{}") } catch (_: Exception) { org.json.JSONObject() }
        val current = all.optJSONObject(host) ?: org.json.JSONObject()
        val controls = arrayOf(
            Triple("JavaScript", "javascript", prefs.getBoolean("javascript", true)),
            Triple("Load images", "images", prefs.getBoolean("load_images", true)),
            Triple("Ads and trackers", "ad_block", host !in (prefs.getStringSet("ad_block_site_exceptions", emptySet()) ?: emptySet()))
        )
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(6), dp(18), dp(4)) }
        val switches = mutableMapOf<String, android.widget.Switch>()
        controls.forEach { (label, key, defaultValue) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this@MainActivity).apply { text = label; setTextColor(textColor); textSize = 14f }, LinearLayout.LayoutParams(0, dp(48), 1f))
            row.addView(android.widget.Switch(this@MainActivity).apply {
                isChecked = if (current.has(key)) current.optBoolean(key) else defaultValue
                switches[key] = this
            })
            box.addView(row)
        }
        android.app.AlertDialog.Builder(this).setTitle("Controls for $host").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val updated = org.json.JSONObject()
                controls.forEach { (_, key, _) -> updated.put(key, switches[key]?.isChecked ?: true) }
                all.put(host, updated)
                val exceptions = prefs.getStringSet("ad_block_site_exceptions", emptySet())?.toMutableSet() ?: mutableSetOf()
                if (switches["ad_block"]?.isChecked == false) exceptions.add(host) else exceptions.remove(host)
                prefs.edit().putString("site_controls", all.toString())
                    .putStringSet("ad_block_site_exceptions", exceptions.toSet()).apply()
                syncProtectionSettings()
                applySiteControls(browser.url)
                browser.reload()
                Toast.makeText(this, "Site permissions saved.", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun applySiteControls(url: String?) {
        if (!::browser.isInitialized) return
        val host = try { Uri.parse(url ?: "").host?.lowercase().orEmpty() } catch (_: Exception) { "" }
        val controls = try { org.json.JSONObject(prefs.getString("site_controls", "{}") ?: "{}").optJSONObject(host) } catch (_: Exception) { null }
        browser.settings.javaScriptEnabled = controls?.optBoolean("javascript", prefs.getBoolean("javascript", true)) ?: prefs.getBoolean("javascript", true)
        browser.settings.loadsImagesAutomatically = controls?.optBoolean("images", prefs.getBoolean("load_images", true)) ?: prefs.getBoolean("load_images", true)
        // Cookie behavior is configured by GeckoRuntime, not Android WebView's CookieManager.
    }

    private fun showSettings() {
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            setBackgroundColor(backgroundColor)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(makeButton("‹", panelColor, textColor, 44).apply { setOnClickListener { if (settingsOnlyMode) finish() else setContentView(browserRoot) } })
        header.addView(TextView(this).apply { text = "  SETTINGS"; textSize = 20f; setTextColor(textColor) })
        screen.addView(header)
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, dp(20)) }
        scroll.addView(content)
        screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        fun heading(text: String) {
            content.addView(TextView(this).apply { this.text = text; textSize = 11f; setTextColor(accentColor); setPadding(0, dp(18), 0, dp(8)) })
        }
        fun note(text: String) {
            content.addView(TextView(this).apply { this.text = text; textSize = 12f; setTextColor(mutedColor); setPadding(0, dp(4), 0, dp(8)) })
        }
        heading("SECURE DNS")
        content.addView(makeButton("Open Android Private DNS settings  ↗", panelColor, textColor, 52).apply {
            textSize = 14f
            setOnClickListener { openSecureDnsSettings() }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        note("Android manages system-wide Secure DNS (DNS-over-HTTPS/TLS). Rustite opens its protected system setting; select a provider there to enable it.")
        content.addView(makeButton("Rustite account", panelColor, textColor, 50).apply { setOnClickListener { showAccountScreen() } }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        content.addView(makeButton("Check for updates", panelColor, textColor, 50).apply { setOnClickListener { checkForUpdates() } }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        content.addView(makeButton("Clear cached website files", panelColor, textColor, 50).apply {
            setOnClickListener {
                if (::browser.isInitialized) {
                    browser.clearCache()
                    Toast.makeText(this@MainActivity, "Temporary web cache cleared.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Open browser mode to clear the GeckoView cache.", Toast.LENGTH_SHORT).show()
                }
            }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        content.addView(makeButton("Open Android Private DNS settings ↗", panelColor, textColor, 50).apply {
            setOnClickListener { openSecureDnsSettings() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        heading("TOOLBAR")
        fun toolbarToggle(label: String, key: String) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = rounded(panelColor, 12); setPadding(dp(12), dp(5), dp(8), dp(5)) }
            row.addView(TextView(this@MainActivity).apply { text = label; textSize = 14f; setTextColor(textColor) }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(android.widget.Switch(this@MainActivity).apply {
                isChecked = prefs.getBoolean(key, true)
                setOnCheckedChangeListener { _, _ ->
                    prefs.edit().putBoolean(key, isChecked).apply()
                    if (!settingsOnlyMode) applyToolbarVisibility()
                }
            })
            content.addView(row, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(6) })
        }
        toolbarToggle("Back button", "toolbar_back")
        toolbarToggle("Forward button", "toolbar_forward")
        toolbarToggle("Home button", "toolbar_home")
        toolbarToggle("Menu button", "toolbar_menu")
        toolbarToggle("Site protection button", "toolbar_protection")
        toolbarToggle("Fullscreen button", "toolbar_fullscreen")
        heading("USER FEATURES")
        content.addView(makeButton("Manage tab groups", panelColor, textColor, 50).apply {
            setOnClickListener {
                if (::browser.isInitialized) showTabGroups()
                else Toast.makeText(this@MainActivity, "Open browser mode to manage tab groups.", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        content.addView(makeButton("Accountmark · encrypted saved logins", panelColor, textColor, 50).apply { setOnClickListener { showAccountmarkManager() } }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        note("Accountmark stores credentials encrypted with Android Keystore on this device. Saved logins are never included in cloud sync.")
                heading("CUSTOMIZATION")
        content.addView(makeButton("Change launcher icon", panelColor, textColor, 50).apply {
            setOnClickListener { showIconChoices() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        content.addView(makeButton("Change app name", panelColor, textColor, 50).apply {
            setOnClickListener { showAppNameChoices() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        content.addView(makeButton("Create custom icon + name shortcut", panelColor, textColor, 50).apply {
            setOnClickListener { beginCustomShortcut() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        note("This creates a custom home-screen shortcut. Android does not allow replacing the installed app's package icon with an arbitrary image at runtime.")

        content.addView(makeButton(if (prefs.getString("browser_lock_hash", null) == null) "Set browser password" else "Change / remove browser password", panelColor, textColor, 50).apply {
            setOnClickListener { showBrowserPasswordSetup() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        note("Launcher changes may take a moment to appear. Browser password is stored only on this device.")
        val versionName = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "Unknown" } catch (_: Exception) { "Unknown" }
        val version = TextView(this).apply {
            text = "Rustite Browser · v$versionName"
            textSize = 12f; setTextColor(mutedColor); gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(16))
            setOnClickListener {
                versionTapCount++
                versionTapReset.removeCallbacksAndMessages(null)
                versionTapReset.postDelayed({ versionTapCount = 0 }, 1800)
                if (versionTapCount >= 10) { versionTapCount = 0; showDeveloperConsole() }
            }
        }
        content.addView(version, LinearLayout.LayoutParams(-1, dp(48)))
        heading("APPEARANCE")
        content.addView(TextView(this).apply { text = "Website brightness"; textSize = 14f; setTextColor(textColor) })
        val brightness = android.widget.SeekBar(this).apply {
            max = 100
            progress = (prefs.getFloat("brightness", 1f) * 100).toInt().coerceIn(5, 100)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: android.widget.SeekBar?, value: Int, fromUser: Boolean) {
                    val level = value.coerceAtLeast(5) / 100f
                    prefs.edit().putFloat("brightness", level).apply()
                    window.attributes = window.attributes.apply { screenBrightness = level }
                }
                override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {}
            })
        }
        content.addView(brightness)
        note("Controls Rustite's screen brightness while the app is open.")
        heading("SEARCH ENGINE")
        val engines = searchEngines().keys.toList()
        val spinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, engines)
            setSelection(engines.indexOf(prefs.getString("search_engine", "Google")).coerceAtLeast(0))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    prefs.edit().putString("search_engine", engines[position]).apply()
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
        }
        content.addView(spinner, LinearLayout.LayoutParams(-1, dp(48)))
        note("Used for address-bar searches and the homepage search form.")
        heading("BROWSER")
        fun toggle(label: String, key: String, initial: Boolean, changed: ((Boolean) -> Unit)? = null) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = rounded(panelColor, 12); setPadding(dp(12), dp(6), dp(8), dp(6)) }
            row.addView(TextView(this@MainActivity).apply { text = label; textSize = 14f; setTextColor(textColor) }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(android.widget.Switch(this@MainActivity).apply {
                isChecked = prefs.getBoolean(key, initial)
                setOnCheckedChangeListener { _, value -> prefs.edit().putBoolean(key, value).apply(); changed?.invoke(value) }
            })
            content.addView(row, LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(8) })
        }
        toggle("JavaScript", "javascript", true) {
            if (::browser.isInitialized) { browser.setJavaScriptEnabledForAllTabs(it); browser.reload() }
        }
        toggle("Desktop site", "desktop", false) {
            if (::browser.isInitialized) { browser.settings.desktopMode = it; browser.reload() }
        }
        toggle("Show side tabs", "tabs_visible", true) {
            tabsVisible = it
            if (::tabRail.isInitialized) tabRail.visibility = if (it) View.VISIBLE else View.GONE
        }
        heading("GESTURES")
        toggle("Pull down to refresh", "pull_refresh_enabled", true)
        note("Swipe down from the top of a webpage to reload it.")
        heading("PRIVACY & PERFORMANCE")
        toggle("Block ads & trackers", "ad_block_enabled", true) {
            if (::browser.isInitialized) {
                browser.setTrackingProtectionEnabledForAllTabs(it)
                syncProtectionSettings()
                browser.reload()
            }
        }
        note("Filters requests to known ad and tracking domains. Site exceptions are available below.")
        val currentHost = try { Uri.parse(browser.url ?: "").host?.lowercase().orEmpty() } catch (_: Exception) { "" }
        if (currentHost.isNotBlank()) {
            val allowedSites = prefs.getStringSet("ad_block_site_exceptions", emptySet())?.toMutableSet() ?: mutableSetOf()
            val exceptionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = rounded(panelColor, 14); setPadding(dp(12), dp(6), dp(8), dp(6)) }
            exceptionRow.addView(TextView(this@MainActivity).apply { text = "Allow ads & trackers on $currentHost"; textSize = 13f; setTextColor(textColor) }, LinearLayout.LayoutParams(0, -2, 1f))
            exceptionRow.addView(android.widget.Switch(this@MainActivity).apply {
                isChecked = currentHost in allowedSites
                setOnCheckedChangeListener { _, allow ->
                    if (allow) allowedSites.add(currentHost) else allowedSites.remove(currentHost)
                    prefs.edit().putStringSet("ad_block_site_exceptions", allowedSites.toSet()).apply()
                    syncProtectionSettings()
                    browser.reload()
                }
            })
            content.addView(exceptionRow, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(8) })
        }
        toggle("Load images", "load_images", true) {
            if (::browser.isInitialized) { browser.settings.loadsImagesAutomatically = it; browser.reload() }
        }
        toggle("Block third-party cookies", "block_third_party_cookies", true) {
            if (::browser.isInitialized) {
                browser.settings.thirdPartyCookiesBlocked = it
                browser.reload()
            }
        }
        content.addView(makeButton("Clear browsing cookies", panelColor, textColor, 50).apply {
            setOnClickListener {
                if (!::browser.isInitialized) {
                    Toast.makeText(this@MainActivity, "Open browser mode to clear GeckoView cookies.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Clear browsing cookies?")
                    .setMessage("This may sign you out of websites. Rustite's saved passwords are not deleted.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        browser.clearCookies { cleared -> runOnUiThread { Toast.makeText(this@MainActivity, if (cleared) "GeckoView website cookies cleared." else "Could not clear GeckoView cookies.", Toast.LENGTH_SHORT).show() } }
                    }.show()
            }
        }, LinearLayout.LayoutParams(-1, dp(50)))
        note("Website cookies and saved Password Manager entries are separate.")
        heading("MORE")
        content.addView(makeButton("Reset settings", Color.rgb(115, 20, 30), Color.WHITE, 50).apply {
            setOnClickListener {
                prefs.edit().clear().apply()
                window.attributes = window.attributes.apply { screenBrightness = -1f }
                Toast.makeText(this@MainActivity, "Preferences reset. Reopen Settings to see defaults.", Toast.LENGTH_LONG).show()
            }
        }, LinearLayout.LayoutParams(-1, dp(50)))
        setContentView(screen)
    }

    private fun searchEngines(): Map<String, String> = linkedMapOf(
        "Google" to "https://www.google.com/search",
        "Bing" to "https://www.bing.com/search",
        "DuckDuckGo" to "https://duckduckgo.com/",
        "Brave Search" to "https://search.brave.com/search",
        "Ecosia" to "https://www.ecosia.org/search"
    )

    private fun launchUpdateInstaller(uri: Uri) {
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            recordDevError("Updater", "Launching installer for verified update download.")
            startActivity(install)
        } catch (error: Exception) {
            recordDevError("Updater", "Installer launch failed.", error)
            Toast.makeText(this, "Could not open the Android installer.", Toast.LENGTH_LONG).show()
        }
    }

    private fun launchUpdateInstaller(apk: java.io.File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            this, "$packageName.fileprovider", apk
        )
        launchUpdateInstaller(uri)
    }

    private fun sha256Of(file: java.io.File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun validateReleaseAssetUrl(raw: String): String {
        val uri = Uri.parse(raw)
        val path = uri.encodedPath.orEmpty()
        // Release tags and asset names are generated from a restricted ASCII alphabet.
        // Reject percent-encoding entirely so encoded separators/dot segments cannot
        // be interpreted differently by Uri, proxies, or GitHub's routing layer.
        val safeReleasePath = Regex(
            "^/mohammedlway3-coder/Rustite/releases/download/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$"
        ).matches(path) &&
            path.split('/').none { it == "." || it == ".." }
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals("github.com", ignoreCase = true) ||
            uri.port !in listOf(-1, 443) ||
            uri.userInfo != null ||
            uri.query != null ||
            uri.fragment != null ||
            !safeReleasePath) {
            throw SecurityException("Update asset URL is not an official Rustite HTTPS release asset")
        }
        return uri.toString()
    }

    private fun requireSha256(value: String, label: String) {
        if (!value.matches(Regex("^[0-9a-fA-F]{64}$"))) {
            throw SecurityException("$label is missing or is not a valid SHA-256 checksum")
        }
    }

    private fun downloadUpdateFile(
        url: String,
        destination: java.io.File,
        maxBytes: Long = 1_500_000_000L,
        expectedBytes: Long? = null
    ) {
        require(maxBytes > 0L) { "Update download size limit is invalid" }
        require(expectedBytes == null || (expectedBytes > 0L && expectedBytes <= maxBytes)) { "Expected update size is invalid" }
        val safeUrl = validateReleaseAssetUrl(url)
        val partial = java.io.File(destination.parentFile, destination.name + ".part")
        val resumeInfo = java.io.File(destination.parentFile, destination.name + ".part.meta")
        partial.parentFile?.mkdirs()
        var lastError: Exception? = null
        var complete = false

        // Keep a validated partial file between retries and app launches. GitHub release
        // assets are immutable; Range + If-Range avoids restarting a large delta on weak Wi-Fi.
        for (attempt in 0 until 5) {
            var connection: java.net.HttpURLConnection? = null
            try {
                val saved = try { if (resumeInfo.isFile) org.json.JSONObject(resumeInfo.readText()) else org.json.JSONObject() }
                    catch (_: Exception) { org.json.JSONObject() }
                val expectedMarker = expectedBytes ?: -1L
                val compatible = saved.optString("url") == safeUrl && saved.optLong("expectedBytes", -2L) == expectedMarker
                if (!compatible || partial.length() > maxBytes || (expectedBytes != null && partial.length() > expectedBytes)) {
                    partial.delete()
                    resumeInfo.delete()
                }
                var offset = if (compatible && partial.isFile) partial.length() else 0L
                if (expectedBytes != null && offset == expectedBytes) { complete = true; break }

                val activeConnection = (java.net.URL(safeUrl).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 30000
                    readTimeout = 90000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Rustite-Android")
                    setRequestProperty("Accept-Encoding", "identity")
                    if (offset > 0L) {
                        setRequestProperty("Range", "bytes=$offset-")
                        saved.optString("etag").takeIf { it.isNotBlank() }?.let { setRequestProperty("If-Range", it) }
                            ?: saved.optString("lastModified").takeIf { it.isNotBlank() }?.let { setRequestProperty("If-Range", it) }
                    }
                }
                connection = activeConnection
                val status = activeConnection.responseCode
                val finalUri = Uri.parse(activeConnection.url.toString())
                if (finalUri.scheme != "https" || finalUri.userInfo != null ||
                    finalUri.host?.lowercase() !in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")) {
                    throw SecurityException("Update download redirected to an untrusted host")
                }

                if (status == 416) {
                    if (expectedBytes != null && offset == expectedBytes) { complete = true; break }
                    partial.delete()
                    resumeInfo.delete()
                    throw java.io.IOException("Update server rejected the saved byte range; restarting the download")
                }
                if (status !in 200..299) throw java.io.IOException("Update server returned HTTP $status")
                var append = offset > 0L && status == 206
                if (offset > 0L && status == 200) {
                    // The server declined the range. Safely restart from byte zero.
                    offset = 0L
                    append = false
                } else if (offset > 0L && status == 206) {
                    val range = activeConnection.getHeaderField("Content-Range").orEmpty()
                    val match = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$").matchEntire(range.trim())
                        ?: throw java.io.IOException("Update server returned an invalid Content-Range")
                    val rangeStart = match.groupValues[1].toLongOrNull()
                    val rangeEnd = match.groupValues[2].toLongOrNull()
                    if (rangeStart != offset || rangeEnd == null || rangeEnd < offset) {
                        throw java.io.IOException("Update server resumed at an unexpected byte")
                    }
                    val totalText = match.groupValues[3]
                    if (expectedBytes != null && totalText != "*" && totalText.toLongOrNull() != expectedBytes) {
                        throw SecurityException("Resumed update has an unexpected total size")
                    }
                } else if (status != 200) {
                    throw java.io.IOException("Update server did not honor the requested byte range")
                }

                val declaredLength = activeConnection.contentLengthLong
                val remainingLimit = maxBytes - offset
                val remainingExpected = expectedBytes?.minus(offset)
                if (declaredLength > remainingLimit ||
                    (remainingExpected != null && declaredLength >= 0L && declaredLength != remainingExpected)) {
                    throw SecurityException("Update download size does not match its manifest")
                }
                val currentEtag = activeConnection.getHeaderField("ETag").orEmpty()
                val currentModified = activeConnection.getHeaderField("Last-Modified").orEmpty()
                val info = org.json.JSONObject()
                    .put("url", safeUrl)
                    .put("expectedBytes", expectedMarker)
                    .put("etag", currentEtag.ifBlank { saved.optString("etag") })
                    .put("lastModified", currentModified.ifBlank { saved.optString("lastModified") })
                val infoTemp = java.io.File(resumeInfo.parentFile, resumeInfo.name + ".tmp")
                infoTemp.writeText(info.toString())
                if (resumeInfo.exists()) resumeInfo.delete()
                if (!infoTemp.renameTo(resumeInfo)) throw java.io.IOException("Could not save update resume information")

                val writeOffset = if (append) offset else 0L
                java.io.RandomAccessFile(partial, "rw").use { output ->
                    if (!append) output.setLength(0L)
                    output.seek(writeOffset)
                    activeConnection.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var total = writeOffset
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > maxBytes || (expectedBytes != null && total > expectedBytes)) {
                                throw SecurityException("Update download exceeded its permitted size")
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                    output.fd.sync()
                }
                val downloaded = partial.length()
                if (expectedBytes != null && downloaded != expectedBytes) {
                    throw java.io.IOException("Update download is incomplete ($downloaded of $expectedBytes bytes)")
                }
                complete = true
                break
            } catch (error: SecurityException) {
                partial.delete()
                resumeInfo.delete()
                throw error
            } catch (error: Exception) {
                lastError = error
                if (attempt < 4) {
                    try { Thread.sleep((1000L shl attempt).coerceAtMost(12000L)) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw java.io.IOException("Update download was interrupted", error)
                    }
                }
            } finally {
                connection?.disconnect()
            }
        }

        if (!complete || !partial.isFile || partial.length() <= 0L) {
            throw java.io.IOException("Update download could not complete after retries; partial data was kept for resume.", lastError)
        }
        if (partial.length() > maxBytes || (expectedBytes != null && partial.length() != expectedBytes)) {
            throw SecurityException("Final update size does not match its manifest")
        }
        if (destination.exists() && !destination.delete()) throw java.io.IOException("Could not replace the previous update download")
        if (!partial.renameTo(destination)) throw java.io.IOException("Could not finalize the update download")
        resumeInfo.delete()
    }

    @Suppress("DEPRECATION")
    private fun verifyUpdateSigningCertificate(apk: java.io.File) {
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            android.content.pm.PackageManager.GET_SIGNATURES
        }
        val installed = packageManager.getPackageInfo(packageName, flags)
        val candidate = packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw IllegalStateException("Reconstructed update is not a valid APK")
        val installedSigners = if (Build.VERSION.SDK_INT >= 28) {
            installed.signingInfo?.apkContentsSigners
        } else installed.signatures
        val candidateSigners = if (Build.VERSION.SDK_INT >= 28) {
            candidate.signingInfo?.apkContentsSigners
        } else candidate.signatures
        if (installed.packageName != candidate.packageName ||
            installedSigners.isNullOrEmpty() || candidateSigners.isNullOrEmpty() ||
            !installedSigners.toSet().containsAll(candidateSigners.toSet()) ||
            !candidateSigners.toSet().containsAll(installedSigners.toSet())) {
            throw SecurityException("Update package identity or signing certificate does not match")
        }
    }

    private fun sha256Of(uri: Uri): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val input = contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("Downloaded APK cannot be opened")
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun checkForUpdates() {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Allow Rustite to install updates, then tap Check for updates again.", Toast.LENGTH_LONG).show()
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        Toast.makeText(this, "Checking for Rustite updates…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val metadataUrl = "https://raw.githubusercontent.com/mohammedlway3-coder/Rustite/updates/latest.json?t=${System.currentTimeMillis()}"
                val connection = java.net.URL(metadataUrl).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 12000
                connection.readTimeout = 12000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "Rustite-Android")
                val metadata = try {
                    if (connection.responseCode !in 200..299) {
                        throw java.io.IOException("Update manifest returned HTTP ${connection.responseCode}")
                    }
                    val finalUri = Uri.parse(connection.url.toString())
                    if (finalUri.scheme != "https" || finalUri.host?.lowercase() != "raw.githubusercontent.com" || finalUri.userInfo != null) {
                        throw SecurityException("Update manifest redirected to an untrusted host")
                    }
                    if (connection.contentLengthLong > 1024L * 1024L) {
                        throw SecurityException("Update manifest is unexpectedly large")
                    }
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    if (body.length > 1024 * 1024) throw SecurityException("Update manifest is unexpectedly large")
                    org.json.JSONObject(body)
                } finally {
                    connection.disconnect()
                }

                RustiteUpdateManifestVerifier.verify(metadata)
                val latestCode = metadata.optLong("versionCode", 0L)
                val latestName = metadata.optString("versionName", "latest build")
                var apkUrl = metadata.optString("apkUrl")
                var expectedSha256 = metadata.optString("sha256")
                var selectedAbi = "universal"
                var selectedAbiMetadata: org.json.JSONObject? = null
                val abiArtifacts = metadata.optJSONObject("apks")
                if (abiArtifacts != null) {
                    val selected = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
                        abiArtifacts.optJSONObject(abi)?.let { abi to it }
                    } ?: throw IllegalStateException("No Rustite APK is published for this device's supported ABIs")
                    selectedAbi = selected.first
                    selectedAbiMetadata = selected.second
                    apkUrl = selected.second.optString("apkUrl")
                    expectedSha256 = selected.second.optString("sha256")
                    if (expectedSha256.isBlank()) throw IllegalStateException("The selected APK has no checksum")
                }

                apkUrl = validateReleaseAssetUrl(apkUrl)
                requireSha256(expectedSha256, "Update APK")
                val packageInfo = packageManager.getPackageInfo(packageName, 0)
                val installedCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
                if (latestCode <= 0L || apkUrl.isBlank()) throw IllegalStateException("Latest build metadata is incomplete")
                if (latestCode <= installedCode) {
                    runOnUiThread { Toast.makeText(this, "Rustite is up to date (build $installedCode).", Toast.LENGTH_LONG).show() }
                    return@Thread
                }

                // Prefer a signed-APK binary delta only when it matches the exact
                // installed base build. Any mismatch or patch failure falls back
                // to the normal ABI-specific APK download below.
                val delta = selectedAbiMetadata?.optJSONObject("delta")
                if (delta != null && delta.optLong("fromVersionCode", -1L) == installedCode) {
                    try {
                        val installedApk = java.io.File(applicationInfo.sourceDir)
                        val installedHash = sha256Of(installedApk)
                        if (installedHash.equals(delta.optString("fromSha256"), ignoreCase = true)) {
                            val patchUrl = validateReleaseAssetUrl(delta.optString("deltaUrl"))
                            val patchHash = delta.optString("deltaSha256")
                            val baseHash = delta.optString("fromSha256")
                            val baseVersion = delta.optLong("fromVersionCode", -1L)
                            val targetVersion = delta.optLong("toVersionCode", -1L)
                            val deltaAbi = delta.optString("abi")
                            val patchSize = delta.optLong("sizeBytes", -1L)
                            val apkSize = selectedAbiMetadata?.optLong("sizeBytes", -1L) ?: -1L
                            requireSha256(patchHash, "Update delta")
                            requireSha256(baseHash, "Delta base APK")
                            if (baseVersion != installedCode || targetVersion != latestCode ||
                                deltaAbi != selectedAbi || patchSize <= 0L || apkSize <= 0L || patchSize >= apkSize) {
                                throw IllegalStateException("Delta metadata does not match this device and update")
                            }
                            if (!installedHash.equals(baseHash, ignoreCase = true)) {
                                throw SecurityException("Installed APK does not match the delta base checksum")
                            }
                            val updateDir = java.io.File(filesDir, "updates").apply { mkdirs() }
                            val patchFile = java.io.File(updateDir, "rustite-$selectedAbi.rdp")
                            val reconstructedApk = java.io.File(updateDir, "rustite-$selectedAbi-$latestCode.apk")
                            downloadUpdateFile(patchUrl, patchFile, maxBytes = patchSize, expectedBytes = patchSize)
                            if (!sha256Of(patchFile).equals(patchHash, ignoreCase = true)) {
                                throw SecurityException("Downloaded delta failed SHA-256 verification")
                            }
                            ApkDeltaPatcher.apply(installedApk, patchFile, reconstructedApk)
                            if (!sha256Of(reconstructedApk).equals(expectedSha256, ignoreCase = true)) {
                                throw SecurityException("Reconstructed APK failed SHA-256 verification")
                            }
                            verifyUpdateSigningCertificate(reconstructedApk)
                            patchFile.delete()
                            runOnUiThread {
                                Toast.makeText(this, "Small Rustite update ready. Review the Android installer to apply it.", Toast.LENGTH_LONG).show()
                                launchUpdateInstaller(reconstructedApk)
                            }
                            return@Thread
                        }
                    } catch (deltaError: Exception) {
                        val resumablePart = java.io.File(
                            java.io.File(filesDir, "updates"),
                            "rustite-$selectedAbi.rdp.part"
                        )
                        if (resumablePart.isFile && resumablePart.length() > 0L &&
                            deltaError !is SecurityException) {
                            throw java.io.IOException(
                                "The small update was interrupted. Download progress was saved; tap Check for updates to resume.",
                                deltaError
                            )
                        }
                        recordDevError("Updater", "Delta update unavailable; falling back to the full signed APK.", deltaError)
                    }
                }

                runOnUiThread {
                    Toast.makeText(this, "Rustite $latestName (build $latestCode, $selectedAbi) found. Downloading…", Toast.LENGTH_LONG).show()
                    pendingUpdateSha256 = expectedSha256.takeIf { it.isNotBlank() }
                    val request = DownloadManager.Request(Uri.parse(apkUrl))
                        .setTitle("Rustite build $latestCode · $selectedAbi")
                        .setDescription("Downloading the Rustite build for $selectedAbi")
                        .setMimeType("application/vnd.android.package-archive")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "rustite-update-$selectedAbi.apk")
                    val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    pendingUpdateDownloadId = manager.enqueue(request)
                    prefs.edit()
                        .putLong("pending_update_download_id", pendingUpdateDownloadId)
                        .putString("pending_update_sha256", pendingUpdateSha256)
                        .apply()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Could not check for updates: ${error.message ?: "network error"}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun homeShortcutMarkup(): String {
        val defaults = listOf(
            Triple("YouTube", "https://www.youtube.com", "▶"),
            Triple("Twitch", "https://www.twitch.tv", "◉"),
            Triple("Discord", "https://discord.com", "◈"),
            Triple("Reddit", "https://www.reddit.com", "◎"),
            Triple("GitHub", "https://github.com", "⌘"),
            Triple("Wikipedia", "https://www.wikipedia.org", "✦")
        )
        val saved = try { org.json.JSONArray(prefs.getString("home_shortcuts", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        val shortcuts = if (saved.length() == 0) defaults else (0 until saved.length()).mapNotNull { i ->
            val item = saved.optJSONObject(i) ?: return@mapNotNull null
            val label = item.optString("title").take(24)
            val url = item.optString("url")
            if (label.isBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) null
            else Triple(label, url, "↗")
        }
        return shortcuts.joinToString("") { item ->
            """<a class="tile" href="${htmlEscape(item.second)}"><span class="icon">${htmlEscape(item.third)}</span>${htmlEscape(item.first)}</a>"""
        }
    }

    private fun htmlEscape(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\\", "&#92;").replace("\"", "&quot;").replace("'", "&#39;")

    private fun showHomeShortcutsManager() {
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16)); setBackgroundColor(backgroundColor) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(makeButton("‹", panelColor, textColor, 44).apply { setOnClickListener { restoreBrowserScreen() } })
        header.addView(TextView(this).apply { text = "  HOMEPAGE SHORTCUTS"; textSize = 17f; setTextColor(textColor) })
        screen.addView(header)
        screen.addView(TextView(this).apply {
            text = "Add favorite websites to Rustite Home. Removing all custom shortcuts restores the defaults."
            textSize = 12f; setTextColor(mutedColor); setPadding(0, dp(12), 0, dp(12))
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render() {
            list.removeAllViews()
            val saved = try { org.json.JSONArray(prefs.getString("home_shortcuts", "[]")) } catch (_: Exception) { org.json.JSONArray() }
            if (saved.length() == 0) list.addView(TextView(this@MainActivity).apply { text = "Using default Rustite shortcuts."; setTextColor(mutedColor); textSize = 13f })
            for (i in 0 until saved.length()) {
                val item = saved.optJSONObject(i) ?: continue
                val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(4), dp(6), dp(4)); background = rounded(panelColor, 12) }
                row.addView(TextView(this@MainActivity).apply {
                    text = item.optString("title") + "\n" + item.optString("url")
                    textSize = 12f; setTextColor(textColor)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(makeButton("Remove", backgroundColor, textColor, 76).apply {
                    textSize = 11f
                    setOnClickListener {
                        val updated = org.json.JSONArray()
                        for (j in 0 until saved.length()) if (j != i) updated.put(saved.get(j))
                        prefs.edit().putString("home_shortcuts", updated.toString()).apply()
                        render()
                    }
                })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
        }
        screen.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        screen.addView(makeButton("＋ Add website shortcut", accentColor, Color.WHITE, 50).apply {
            setOnClickListener {
                val fields = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0) }
                val title = EditText(this@MainActivity).apply { hint = "Shortcut name" }
                val url = EditText(this@MainActivity).apply { hint = "https://example.com"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI }
                fields.addView(title); fields.addView(url)
                val dialog = android.app.AlertDialog.Builder(this@MainActivity).setTitle("Add homepage shortcut").setView(fields)
                    .setNegativeButton("Cancel", null).setPositiveButton("Add", null).create()
                dialog.setOnShowListener {
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val label = title.text.toString().trim()
                        val parsed = Uri.parse(url.text.toString().trim())
                        if (label.isBlank() || (parsed.scheme != "https" && parsed.scheme != "http") || parsed.host.isNullOrBlank()) {
                            url.error = "Enter a name and valid HTTP or HTTPS address"; return@setOnClickListener
                        }
                        val updated = try { org.json.JSONArray(prefs.getString("home_shortcuts", "[]")) } catch (_: Exception) { org.json.JSONArray() }
                        if (updated.length() >= 18) { Toast.makeText(this@MainActivity, "Maximum 18 shortcuts.", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                        if ((0 until updated.length()).any { updated.optJSONObject(it)?.optString("url") == parsed.toString() }) {
                            url.error = "Shortcut already exists"; return@setOnClickListener
                        }
                        updated.put(org.json.JSONObject().put("title", label.take(24)).put("url", parsed.toString()))
                        prefs.edit().putString("home_shortcuts", updated.toString()).apply()
                        dialog.dismiss(); render()
                    }
                }
                dialog.show()
            }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) })
        screen.addView(makeButton("Open Rustite Home", panelColor, textColor, 48).apply {
            setOnClickListener { restoreBrowserScreen(); loadHome() }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) })
        setContentView(screen)
        render()
    }

    private fun showDownloads() {
        val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16)); setBackgroundColor(backgroundColor) }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(makeButton("‹", panelColor, textColor, 44).apply { setOnClickListener { restoreBrowserScreen() } })
        header.addView(TextView(this).apply { text = "  DOWNLOADS"; textSize = 19f; setTextColor(textColor) }, LinearLayout.LayoutParams(0, -2, 1f))
        val refresh = makeButton("↻", panelColor, accentColor, 44).apply { contentDescription = "Refresh downloads" }
        header.addView(refresh)
        screen.addView(header)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun renderDownloads() {
            list.removeAllViews()
            manager.query(DownloadManager.Query())?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    list.addView(TextView(this@MainActivity).apply {
                        text = "No downloads yet. Files downloaded from websites will appear here."
                        textSize = 13f; setTextColor(mutedColor); setPadding(dp(4), dp(18), dp(4), dp(18))
                    })
                } else do {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                    val title = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)) ?: "Download"
                    val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val soFar = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val state = when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> "Completed"
                        DownloadManager.STATUS_FAILED -> "Failed"
                        DownloadManager.STATUS_PAUSED -> "Paused"
                        DownloadManager.STATUS_PENDING -> "Waiting"
                        DownloadManager.STATUS_RUNNING -> if (total > 0) "Downloading · " + (soFar * 100 / total) + "%" else "Downloading"
                        else -> "Unknown status"
                    }
                    val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(panelColor, 12) }
                    row.addView(TextView(this@MainActivity).apply { text = title; textSize = 13f; setTextColor(textColor); maxLines = 2 })
                    row.addView(TextView(this@MainActivity).apply { text = state; textSize = 11f; setTextColor(if (status == DownloadManager.STATUS_FAILED) accentColor else mutedColor); setPadding(0, dp(4), 0, dp(8)) })
                    val actions = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                    if (status == DownloadManager.STATUS_SUCCESSFUL) actions.addView(makeButton("Open", accentColor, Color.WHITE, 72).apply {
                        textSize = 11f
                        setOnClickListener {
                            val uri = manager.getUriForDownloadedFile(id)
                            if (uri != null) try {
                                val mime = manager.getMimeTypeForDownloadedFile(id) ?: "*/*"
                                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            } catch (_: Exception) { Toast.makeText(this@MainActivity, "No app can open this file.", Toast.LENGTH_SHORT).show() }
                        }
                    }, LinearLayout.LayoutParams(dp(76), dp(40)).apply { rightMargin = dp(7) })
                    actions.addView(makeButton("Remove", backgroundColor, textColor, 76).apply {
                        textSize = 11f
                        setOnClickListener {
                            android.app.AlertDialog.Builder(this@MainActivity).setTitle("Remove download?")
                                .setMessage("This also removes its downloaded file.")
                                .setNegativeButton("Cancel", null).setPositiveButton("Remove") { _, _ -> manager.remove(id); renderDownloads() }.show()
                        }
                    }, LinearLayout.LayoutParams(dp(82), dp(40)))
                    row.addView(actions)
                    list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                } while (cursor.moveToNext())
            }
        }
        refresh.setOnClickListener { renderDownloads() }
        screen.addView(ScrollView(this).apply { isFillViewport = true; addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
        setContentView(screen)
        renderDownloads()
    }

    private fun showWebsiteSurface() {
        homeRenderer.stopLoading()
        homeRenderer.visibility = View.GONE
        browser.visibility = View.VISIBLE
    }

    private fun loadHome() {
        if (tabs.isNotEmpty()) {
            tabs[activeTab].url = "rustite://home"
            tabs[activeTab].title = "Rustite Home"
        }
        val action = searchEngines()[prefs.getString("search_engine", "Google") ?: "Google"] ?: searchEngines()["Google"]!!
        val html = HOME_HTML.replace("SEARCH_ACTION_URL", action).replace("QUICK_ACCESS_HTML", homeShortcutMarkup())
        browser.stopLoading()
        browser.visibility = View.GONE
        homeRenderer.visibility = View.VISIBLE
        homeRenderer.loadData(html, "text/html", HOME_URL)
        pageOverlay.visibility = View.GONE
        uiHandler.removeCallbacks(showLoadingOverlay)
        loadingAnimator?.cancel()
        address.setText("rustite://home")
        pageTitle.text = "RUSTITE HOME"
        if (tabs.isNotEmpty()) refreshTabRail()
        saveBrowserSession()
    }

    private fun setFullscreen(enabled: Boolean) {
        bottomToolbar.visibility = if (enabled) View.GONE else View.VISIBLE
        tabScroll.visibility = if (enabled) View.GONE else if (tabsVisible) View.VISIBLE else View.GONE
        progress.visibility = if (enabled) View.GONE else View.VISIBLE
        pageTitle.visibility = if (enabled) View.GONE else View.VISIBLE
        fullscreenButtonOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    private fun toggleTabs() {
        tabsVisible = !tabsVisible
        tabRail.visibility = if (tabsVisible) View.VISIBLE else View.GONE
    }

    private fun resetCraneOverlay() {
        if (!::pageOverlay.isInitialized) return
        loadingAnimator?.cancel()
        val crane = pageOverlay.getChildAt(0) as? TextView
        crane?.text = "🏗️"
        crane?.rotation = 0f
        val cargo = pageOverlay.getChildAt(1) as? LinearLayout
        cargo?.removeAllViews()
        listOf("💣", "💣", "💣").forEachIndexed { i, symbol ->
            cargo?.addView(TextView(this).apply {
                text = symbol
                textSize = 27f
                gravity = Gravity.CENTER
                tag = "cargo_$i"
            }, LinearLayout.LayoutParams(dp(42), dp(48)))
        }
        loadingLabel.text = "RUSTITE CRANE CREW IS STACKING CARGO…"
        loadingLabel.setTextColor(accentColor)
        while (pageOverlay.childCount > 3) pageOverlay.removeViewAt(pageOverlay.childCount - 1)
    }

    private fun startCraneAnimation() {
        if (!::pageOverlay.isInitialized) return
        val crane = pageOverlay.getChildAt(0) ?: return
        val cargo = pageOverlay.getChildAt(1) as? LinearLayout ?: return
        val animations = mutableListOf<android.animation.Animator>()
        animations.add(ObjectAnimator.ofFloat(crane, View.ROTATION, -3f, 3f, -3f).apply { duration = 900; repeatCount = ObjectAnimator.INFINITE })
        for (i in 0 until cargo.childCount) {
            val item = cargo.getChildAt(i)
            animations.add(ObjectAnimator.ofFloat(item, View.TRANSLATION_Y, dp(7).toFloat(), 0f).apply {
                duration = 520
                startDelay = i * 240L
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.REVERSE
            })
        }
        loadingAnimator = AnimatorSet().apply { playTogether(animations); interpolator = DecelerateInterpolator(); start() }
    }

    private fun refreshTabRail() {
        if (!::tabRail.isInitialized) return
        tabRail.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            val selected = index in selectedTabs
            val tabButton = makeButton((index + 1).toString(),
                when { selected -> Color.rgb(125, 28, 40); index == activeTab -> accentColor; else -> backgroundColor },
                Color.WHITE, 48).apply {
                textSize = 12f
                tab.icon?.let { setCompoundDrawablesWithIntrinsicBounds(null, BitmapDrawable(resources, it), null, null) }
                compoundDrawablePadding = dp(1)
                contentDescription = "Tab ${index + 1}: ${tab.title}${if (tab.group.isNotBlank()) ", group " + tab.group else ""}${if (selected) ", selected" else ""}"
                setOnClickListener {
                    if (selectionMode) {
                        if (!selectedTabs.add(index)) selectedTabs.remove(index)
                        if (selectedTabs.isEmpty()) {
                            selectionMode = false
                            dismissTabActionPopup()
                        } else showTabActionPopup()
                        refreshTabRail()
                    } else switchTab(index)
                }
                setOnLongClickListener {
                    selectionMode = true
                    selectedTabs.add(index)
                    refreshTabRail()
                    showTabActionPopup()
                    true
                }
            }
            // Avoid restarting per-tab animations every time a title/favicon changes.
            tabRail.addView(tabButton, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(7) })
        }
        tabRail.addView(makeButton("+", backgroundColor, accentColor, 48).apply {
            contentDescription = "New tab"
            setOnClickListener { if (!selectionMode) addTab() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        tabRail.addView(TextView(this).apply {
            text = if (selectionMode) "${selectedTabs.size}\nSELECTED" else "HOLD\nTO\nSELECT"
            textSize = 7f; gravity = Gravity.CENTER; setTextColor(mutedColor); setPadding(0, dp(8), 0, 0)
        })
    }

    private fun addTab() {
        if (activeTab in tabs.indices) tabs[activeTab].engineSession = browser.currentSession
        val newSession = browser.createTabSession()
        tabs.add(TabState(engineSession = newSession))
        activeTab = tabs.lastIndex
        selectionMode = false
        selectedTabs.clear()
        refreshTabRail()
        loadHome()
        saveBrowserSession()
    }

    private fun normalizedTabUrl(url: String?): String =
        if (url.isNullOrBlank() || url.startsWith(HOME_URL)) "rustite://home" else url

    private fun switchTab(index: Int) {
        if (index !in tabs.indices || index == activeTab) return
        val current = normalizedTabUrl(browser.url)
        if (current != "rustite://home" || tabs[activeTab].url == "rustite://home") tabs[activeTab].url = current
        tabs[activeTab].engineSession = browser.currentSession
        loadTabAt(index)
    }

    private fun loadTabAt(index: Int) {
        if (index !in tabs.indices) return
        val targetTab = tabs[index]
        val target = targetTab.url
        val needsLoad = targetTab.engineSession == null
        if (needsLoad) {
            targetTab.engineSession = browser.createTabSession()
        } else {
            browser.attachSession(targetTab.engineSession!!, target)
        }
        activeTab = index
        if (target == "rustite://home" || target.isBlank()) {
            loadHome()
        } else {
            showWebsiteSurface()
            if (needsLoad) browser.loadUrl(target)
            else if (!address.hasFocus()) address.setText(target)
        }
        refreshTabRail()
        saveBrowserSession()
    }

    private fun recordRecentlyClosed(tab: TabState) {
        val url = normalizedTabUrl(tab.url)
        if (url == "rustite://home") return
        val history = try { org.json.JSONArray(browserSessionPrefs.getString("recently_closed_tabs", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        val updated = org.json.JSONArray().put(org.json.JSONObject().put("url", url).put("title", tab.title))
        for (i in 0 until minOf(history.length(), 19)) history.optJSONObject(i)?.let { updated.put(it) }
        browserSessionPrefs.edit().putString("recently_closed_tabs", updated.toString()).apply()
    }

    private fun restoreLastClosedTab() {
        val history = try { org.json.JSONArray(browserSessionPrefs.getString("recently_closed_tabs", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        if (history.length() == 0) {
            Toast.makeText(this, "No recently closed tabs.", Toast.LENGTH_SHORT).show()
            return
        }
        val item = history.optJSONObject(0) ?: return
        val url = item.optString("url")
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        tabs.add(TabState(url = url, title = item.optString("title", url)))
        history.remove(0)
        browserSessionPrefs.edit().putString("recently_closed_tabs", history.toString()).apply()
        activeTab = tabs.lastIndex
        refreshTabRail()
        loadTabAt(activeTab)
        Toast.makeText(this, "Tab restored.", Toast.LENGTH_SHORT).show()
    }

    private fun closeTab(index: Int) {
        if (tabs.size <= 1 || index !in tabs.indices) return
        if (index == activeTab) {
            tabs[index].url = normalizedTabUrl(browser.url)
            tabs[index].engineSession = browser.currentSession
        }
        recordRecentlyClosed(tabs[index])
        val removed = tabs.removeAt(index)
        selectedTabs.clear()
        selectionMode = false
        dismissTabActionPopup()
        if (index < activeTab) activeTab--
        else if (index == activeTab) activeTab = minOf(index, tabs.lastIndex)
        loadTabAt(activeTab)
        removed.engineSession?.let { browser.closeTabSession(it) }
        saveBrowserSession()
    }

    private fun closeSelectedTabs() {
        if (selectedTabs.isEmpty()) return
        // Save the live page before rebuilding the tab list, so an unselected
        // active tab keeps its latest URL when tabs before it are closed.
        if (activeTab in tabs.indices) {
            tabs[activeTab].url = normalizedTabUrl(browser.url)
            tabs[activeTab].engineSession = browser.currentSession
        }
        if (selectedTabs.size >= tabs.size) selectedTabs.remove(activeTab)
        val oldActive = activeTab
        val removedBeforeActive = selectedTabs.count { it < oldActive }
        val removedTabs = selectedTabs.sorted().mapNotNull { index ->
            if (index in tabs.indices) tabs[index].also { recordRecentlyClosed(it) } else null
        }
        selectedTabs.sortedDescending().forEach { if (it in tabs.indices) tabs.removeAt(it) }
        if (tabs.isEmpty()) tabs.add(TabState())
        activeTab = (oldActive - removedBeforeActive).coerceIn(0, tabs.lastIndex)
        selectedTabs.clear()
        selectionMode = false
        dismissTabActionPopup()
        loadTabAt(activeTab)
        removedTabs.mapNotNull { it.engineSession }.forEach { browser.closeTabSession(it) }
        saveBrowserSession()
    }

    private fun closeOtherTabs() {
        if (tabs.isEmpty()) return
        val keep = tabs[activeTab]
        val discarded = tabs.filterIndexed { index, _ -> index != activeTab }
        discarded.forEach { recordRecentlyClosed(it) }
        tabs.clear()
        tabs.add(keep)
        activeTab = 0
        selectedTabs.clear()
        selectionMode = false
        dismissTabActionPopup()
        loadTabAt(0)
        discarded.mapNotNull { it.engineSession }.forEach { browser.closeTabSession(it) }
        saveBrowserSession()
    }

    /**
     * GeckoView only hands non-web protocols to Rustite after a user gesture.
     * Keep the allowlist narrow; never auto-launch intent: URLs or arbitrary schemes.
     */
    private fun handleGeckoExternalProtocol(rawUrl: String) {
        val uri = try { Uri.parse(rawUrl) } catch (_: Exception) { return }
        val scheme = uri.scheme?.lowercase() ?: return
        if (scheme !in setOf("mailto", "tel", "sms", "geo")) {
            Toast.makeText(this, "This link type is not allowed to open external apps.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "No compatible app is available for this link.", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * GeckoView external responses are surfaced through ContentDelegate. Android's
     * DownloadManager performs the transfer so downloads remain visible in Rustite's
     * existing Downloads screen. This re-requests the response URL; authenticated
     * download streaming will need a Gecko-backed transfer adapter in a later slice.
     */
    private fun enqueueGeckoDownload(url: String, mimeType: String?, contentDisposition: String?) {
        val uri = try { Uri.parse(url) } catch (_: Exception) { null }
        if (uri?.scheme !in setOf("https", "http")) {
            Toast.makeText(this, "This download type is not supported yet.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
                .replace(Regex("""[\\\\/:*?"<>|]"""), "_").take(120).trimStart('.')
                .ifBlank { "download" }
            val request = DownloadManager.Request(uri)
                .setTitle(fileName)
                .setDescription("Downloading from Rustite")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            if (!mimeType.isNullOrBlank()) request.setMimeType(mimeType)
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            Toast.makeText(this, "Download started: $fileName", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Could not start download: ${error.localizedMessage ?: "unsupported file"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun navigate(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        val candidate = if (text.contains(" ") || (!text.contains(".") && !text.startsWith("http"))) {
            val base = searchEngines()[prefs.getString("search_engine", "Google") ?: "Google"] ?: searchEngines()["Google"]!!
            base + (if (base.contains("?")) "&" else "?") + "q=" + Uri.encode(text)
        } else if (text.startsWith("http://") || text.startsWith("https://")) text else "https://$text"
        tabs[activeTab].url = candidate
        tabs[activeTab].title = candidate
        tabs[activeTab].icon = null
        refreshTabRail()
        showWebsiteSurface()
        browser.loadUrl(candidate)
        saveBrowserSession()
        address.clearFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveBrowserSession(forceDisk = true)
        if (::browser.isInitialized) browser.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        saveBrowserSession(forceDisk = true)
        if (::browser.isInitialized) {
            if (activeWebAuthnResult == null) {
                browser.onPause()
            } else {
                // The FIDO/credential activity temporarily covers Rustite. Keep the
                // originating Gecko session and its JS timers active until Android
                // returns the result, otherwise the pending navigator.credentials
                // operation may be interrupted while the system UI is in front.
                recordDevEvent("WebAuthn", "Keeping the Gecko session and JavaScript timers active while Android passkey UI is open")
            }
        }
        loadingAnimator?.pause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::browser.isInitialized) {
            browser.onResume()
        }
        loadingAnimator?.resume()
        // The user may have verified their email in another app/browser.
        accountStatusRefresh?.invoke()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Favicons are decorative and can be recreated; release them first under pressure.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            tabs.forEach { it.icon = null }
            if (::tabRail.isInitialized) refreshTabRail()
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && ::browser.isInitialized) {
            browser.clearFocus()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_L -> {
                    address.requestFocus()
                    address.selectAll()
                    val input = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                    input?.showSoftInput(address, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    return true
                }
                KeyEvent.KEYCODE_T -> {
                    if (event.isShiftPressed) restoreLastClosedTab() else addTab()
                    return true
                }
                KeyEvent.KEYCODE_W -> {
                    if (tabs.size > 1) closeTab(activeTab) else loadHome()
                    return true
                }
                KeyEvent.KEYCODE_TAB -> {
                    if (tabs.size > 1) {
                        val direction = if (event.isShiftPressed) -1 else 1
                        loadTabAt((activeTab + direction + tabs.size) % tabs.size)
                    }
                    return true
                }
                KeyEvent.KEYCODE_R -> { browser.reload(); return true }
                KeyEvent.KEYCODE_F -> { browser.showFindDialog(null, true); return true }
                KeyEvent.KEYCODE_D -> { addCurrentBookmark(); return true }
                KeyEvent.KEYCODE_J -> {
                    if (event.isShiftPressed) { showDeveloperConsole(); return true }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        cancelPendingWebAuthnActivities()
        cloudSyncHandler.removeCallbacks(cloudSyncRunnable)
        saveBrowserSession(forceDisk = true)
        if (updateReceiverRegistered) {
            try { unregisterReceiver(updateDownloadReceiver) } catch (_: Exception) { }
            updateReceiverRegistered = false
        }
        uiHandler.removeCallbacks(showLoadingOverlay)
        loadingAnimator?.cancel()
        if (::browser.isInitialized) {
            browser.stopLoading()
            browser.destroy()
        }
        if (::homeRenderer.isInitialized) {
            homeRenderer.stopLoading()
            homeRenderer.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val BROWSER_SESSION_SAVE_DEBOUNCE_MS = 350L
        private const val HOME_URL = "https://rustite.local/"
        private val HOME_HTML = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="color-scheme" content="dark">
              <title>Rustite Home</title>
              <style>
                *{box-sizing:border-box} body{margin:0;min-height:100vh;background:radial-gradient(ellipse at 50% 0%,#3a1017 0%,#160d10 38%,#070709 78%);color:#f5f3fa;font-family:Arial,sans-serif}
                .wrap{max-width:760px;margin:auto;padding:11vh 24px 48px}.brand{text-align:center;font-size:13px;letter-spacing:5px;color:#eb2337;font-weight:800}
                h1{text-align:center;font-size:clamp(38px,9vw,64px);letter-spacing:3px;margin:12px 0 4px;font-weight:900}
                .tag{text-align:center;color:#a49a9e;font-size:13px;letter-spacing:2px;margin-bottom:38px}
                .search{display:flex;background:#17171b;border:1px solid #78202d;border-radius:17px;padding:7px;box-shadow:0 0 28px #ff26331f}
                .search input{min-width:0;flex:1;background:transparent;border:0;outline:0;color:white;font-size:16px;padding:12px}
                .search button{border:0;border-radius:12px;background:#d91f35;color:white;font-weight:800;padding:0 20px;font-size:14px}
                h2{font-size:11px;letter-spacing:3px;color:#aaa3b8;margin:38px 0 14px}
                .grid{display:grid;grid-template-columns:repeat(3,1fr);gap:12px}
                a.tile{display:flex;min-height:94px;flex-direction:column;justify-content:center;align-items:center;gap:10px;text-decoration:none;color:#f5f3fa;background:#151519;border:1px solid #382027;border-radius:16px;font-size:13px;font-weight:700}
                .icon{font-size:25px;color:#ff5365}.tile:active{border-color:#eb2337;background:#281116}
                .foot{text-align:center;color:#82777c;font-size:11px;letter-spacing:2px;margin-top:42px}
                @media(min-width:600px){.wrap{padding-top:13vh}.grid{grid-template-columns:repeat(3,1fr)}}
              </style>
            </head>
            <body><main class="wrap">
              <div class="brand">◈ RUSTITE BROWSER</div>
              <h1>LEVEL UP<br>YOUR WEB</h1>
              <div class="tag">YOUR SPACE. YOUR INTERNET.</div>
              <form class="search" action="SEARCH_ACTION_URL" method="get">
                <input name="q" type="search" placeholder="Search the web..." autocomplete="off" aria-label="Search the web">
                <button type="submit">SEARCH ↗</button>
              </form>
              <h2>QUICK ACCESS</h2>
              <section class="grid">QUICK_ACCESS_HTML</section>
              <div class="foot">BUILT FOR THE OPEN WEB · RUSTITE</div>
            </main></body></html>
        """.trimIndent()
    }
}