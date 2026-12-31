package dev.rustite

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** Infinite-feeling spatial workspace. Website WebViews remain live and interactive on the board. */
class VoidActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("rustite_settings", MODE_PRIVATE) }
    private val boardPrefs by lazy { getSharedPreferences("rustite_void", MODE_PRIVATE) }
    private val boardSaveHandler = Handler(Looper.getMainLooper())
    private val persistBoardRunnable = Runnable { persistBoardNow() }
    private lateinit var viewport: FrameLayout
    private lateinit var board: FrameLayout
    private var boardScale = 1f
    private var boardX = 0f
    private var boardY = 0f
    private var centered = false
    private var activeSpawnerPopup: PopupWindow? = null
    private var gestureScaleDetector: ScaleGestureDetector? = null
    private val cardViews = mutableMapOf<String, View>()
    private val cards = mutableMapOf<String, JSONObject>()
    private val webViews = mutableListOf<WebView>()
    private var pendingImageNoteId: String? = null
    private var pendingImageCard = false
    private var pendingImageX = 2660f
    private var pendingImageY = 2260f
    private val exportWorkspacePicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.rustite.void")) { uri -> if (uri != null) promptWorkspacePassword(uri, exporting = true) }
    private val importWorkspacePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) promptWorkspacePassword(uri, exporting = false) }
    private val nets = mutableMapOf<String, JSONObject>()
    private lateinit var connectorLayer: View
    private val imagePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) { pendingImageNoteId = null; pendingImageCard = false; return@registerForActivityResult }
        if (pendingImageCard) {
            uris.forEach { uri ->
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addImageCard(uri.toString(), x = pendingImageX, y = pendingImageY)
                } catch (_: Exception) { }
            }
            pendingImageCard = false
            return@registerForActivityResult
        }
        val id = pendingImageNoteId ?: return@registerForActivityResult
        val existing = cards[id]?.optJSONArray("images") ?: JSONArray()
        uris.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                existing.put(uri.toString())
            } catch (_: Exception) { }
        }
        cards[id]?.put("images", existing)
        cardViews[id]?.let { shell ->
            val body = (shell as? LinearLayout)?.getChildAt(1) as? LinearLayout
            val strip = body?.findViewWithTag<LinearLayout>("note_images_$id")
            if (strip != null) renderNoteImages(id, strip, existing)
        }
        saveBoard()
        pendingImageNoteId = null
    }
    private val cardWebViews = mutableMapOf<String, WebView>()
    private val popupWebViewsByCard = mutableMapOf<String, MutableSet<WebView>>()
    private var pendingWebPermission: android.webkit.PermissionRequest? = null
    private val webPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val request = pendingWebPermission
        pendingWebPermission = null
        if (request != null) {
            val granted = request.resources.filter { resource ->
                when (resource) {
                    android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                        results[android.Manifest.permission.CAMERA] == true ||
                            checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                        results[android.Manifest.permission.RECORD_AUDIO] == true ||
                            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    else -> false
                }
            }.toTypedArray()
            if (granted.isNotEmpty()) request.grant(granted) else request.deny()
        }
    }
    private var fileChooserCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null
    private var pendingWorkspaceImport: VoidWorkspaceArchive.Workspace? = null
    private val webFilePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileChooserCallback?.onReceiveValue(if (uri == null) null else arrayOf(uri))
        fileChooserCallback = null
    }
    private val bg = Color.rgb(5, 6, 10)
    private val panel = Color.rgb(19, 22, 30)
    private val accent = Color.rgb(225, 31, 52)
    private val fg = Color.rgb(240, 243, 248)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        buildUi()
        // Keep ordinary website resources in WebView's standard cache.
        // Do not scan or purge caches during workspace startup.
        migrateLegacyBoardPreferences()
        restoreBoard()
        intent.getStringExtra("rustite_void_add_url")?.trim()?.takeIf {
            classifyVoidNavigation(it) == VoidNavigationKind.WEB
        }?.let { target ->
            val id = UUID.randomUUID().toString()
            addWebsite(target, id = id, x = 2260f, y = 2260f)
            viewport.post { teleportTo(id) }
            recordVoidEvent("Received browser page in Void: " + android.net.Uri.parse(target).host.orEmpty())
        }
        recordVoidEvent("Void workspace opened")
        val pendingPath = getSharedPreferences("rustite_void", MODE_PRIVATE).getString("pending_open_path", null)
        if (!pendingPath.isNullOrBlank()) {
            val pendingFile = java.io.File(pendingPath)
            if (pendingFile.isFile) promptWorkspacePassword(android.net.Uri.fromFile(pendingFile), exporting = false)
            else getSharedPreferences("rustite_void", MODE_PRIVATE).edit().remove("pending_open_path").apply()
        }
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        viewport = FrameLayout(this).apply {
            setBackgroundColor(bg)
            setOnDragListener { target, event -> handleSpawnerDrag(target, event) }
        }
        root.addView(viewport, FrameLayout.LayoutParams(-1, -1))
        board = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(7, 8, 13))
            background = GradientDrawable().apply {
                setColor(Color.rgb(7, 8, 13))
                setStroke(dp(1), Color.rgb(18, 21, 29))
            }
        }
        viewport.addView(board, FrameLayout.LayoutParams(dp(5000), dp(5000)))
        connectorLayer = object : View(this) {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(225, 31, 52)
                strokeWidth = dp(3).toFloat()
                style = android.graphics.Paint.Style.STROKE
                alpha = 210
            }
            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                nets.values.forEach { net ->
                    val members = net.optJSONArray("members") ?: return@forEach
                    val first = cardViews[members.optString(0)] ?: return@forEach
                    val sx = first.x + first.width / 2f
                    val sy = first.y + first.height / 2f
                    for (i in 1 until members.length()) {
                        val other = cardViews[members.optString(i)] ?: continue
                        canvas.drawLine(sx, sy, other.x + other.width / 2f, other.y + other.height / 2f, paint)
                    }
                }
            }
        }
        board.addView(connectorLayer, FrameLayout.LayoutParams(-1, -1))
        installCardDropTargets(board)
        viewport.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!centered) {
                boardX = viewport.width / 2f - dp(2500)
                boardY = viewport.height / 2f - dp(2500)
                centered = true
                applyBoardTransform()
            }
        }
        board.pivotX = 0f
        board.pivotY = 0f
        gestureScaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val viewportLocation = IntArray(2)
                val rootLocation = IntArray(2)
                viewport.getLocationOnScreen(viewportLocation)
                window.decorView.getLocationOnScreen(rootLocation)
                val focusX = detector.focusX + rootLocation[0] - viewportLocation[0]
                val focusY = detector.focusY + rootLocation[1] - viewportLocation[1]
                val old = boardScale
                boardScale = (boardScale * detector.scaleFactor).coerceIn(.35f, 3.0f)
                val ratio = boardScale / old
                boardX = focusX - (focusX - boardX) * ratio
                boardY = focusY - (focusY - boardY) * ratio
                applyBoardTransform()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                saveBoard()
            }
        })
        var lastX = 0f
        var lastY = 0f
        board.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = event.rawX; lastY = event.rawY }
                MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                    boardX += event.rawX - lastX
                    boardY += event.rawY - lastY
                    applyBoardTransform()
                    lastX = event.rawX; lastY = event.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> saveBoard()
            }
            true
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = rounded(Color.rgb(13, 15, 22), 18)
            elevation = dp(14).toFloat()
        }
        toolbar.addView(TextView(this).apply {
            text = "◈"
            textSize = 23f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
        }, LinearLayout.LayoutParams(-1, dp(42)))
        toolbar.addView(toolButton("＋") { showSpawnerPalette(it) },
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(5) })
        toolbar.addView(toolButton("⌖") { showTeleportPicker() },
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(5) })
        toolbar.addView(toolButton("WEB") { openBrowserMode() },
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(5) })
        toolbar.addView(toolButton("⋮") { showVoidMenu(it) },
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(5) })
        root.addView(toolbar, FrameLayout.LayoutParams(dp(68), -2, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply {
            rightMargin = dp(10)
        })
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(root)
    }

    private fun showSpawnerPalette(anchor: View) {
        val palette = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(Color.rgb(20, 23, 32), 16)
            elevation = dp(18).toFloat()
        }
        val popup = PopupWindow(palette, dp(190), -2, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(rounded(Color.TRANSPARENT, 16))
            setOnDismissListener { if (activeSpawnerPopup === this) activeSpawnerPopup = null }
        }
        activeSpawnerPopup = popup
        listOf("🌐  Website" to "web", "✎  Note" to "note", "▧  Image" to "image", "▣  Docker" to "docker").forEach { (label, kind) ->
            val row = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(fg)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(12), 0)
                minHeight = dp(54)
                background = rounded(Color.rgb(31, 34, 45), 11)
                setOnClickListener {
                    val location = IntArray(2)
                    viewport.getLocationOnScreen(location)
                    placeNewCard(kind, location[0] + viewport.width / 2f, location[1] + viewport.height / 2f)
                    popup.dismiss()
                }
                setOnLongClickListener { source ->
                    val clip = ClipData.newPlainText("rustite-void-card", kind)
                    source.startDragAndDrop(clip, View.DragShadowBuilder(source), kind, 0)
                }
            }
            palette.addView(row, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(6) })
        }
        popup.showAsDropDown(anchor, -dp(205), -dp(8), Gravity.LEFT)
    }

    private fun placeNewCard(kind: String, rawX: Float, rawY: Float) {
        val location = IntArray(2)
        viewport.getLocationOnScreen(location)
        val viewportX = rawX - location[0]
        val viewportY = rawY - location[1]
        val cardX = (viewportX - boardX) / boardScale - dp(180)
        val cardY = (viewportY - boardY) / boardScale - dp(30)
        when (kind) {
            "web" -> promptWebsite(cardX, cardY)
            "note" -> addNote(x = cardX, y = cardY)
            "docker" -> addDocker(x = cardX, y = cardY)
            "image" -> {
                pendingImageNoteId = null
                pendingImageCard = true
                pendingImageX = cardX
                pendingImageY = cardY
                imagePicker.launch(arrayOf("image/*"))
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        gestureScaleDetector?.onTouchEvent(event)
        if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_POINTER_UP) return true
        return super.dispatchTouchEvent(event)
    }

    private fun probeVoidWebAuthnCapabilities(webView: WebView) {
        // WebView evaluateJavascript does not await Promises. Store the async
        // authenticator result under a per-probe key, then poll it from Android.
        val resultKey = "__rustiteWebAuthnProbe_" + UUID.randomUUID().toString().replace("-", "")
        val script = """
            (() => {
              const key = ${JSONObject.quote(resultKey)};
              const pk = globalThis.PublicKeyCredential;
              const credentials = navigator.credentials;
              const report = {
                secureContext: globalThis.isSecureContext === true,
                publicKeyCredential: typeof pk === "function",
                credentialsGet: !!credentials && typeof credentials.get === "function",
                credentialsCreate: !!credentials && typeof credentials.create === "function",
                platformAvailabilityMethod: !!pk &&
                  typeof pk.isUserVerifyingPlatformAuthenticatorAvailable === "function",
                conditionalMediationMethod: !!pk &&
                  typeof pk.isConditionalMediationAvailable === "function",
                platformAuthenticatorAvailable: null,
                platformAvailabilityError: null
              };
              const finish = () => { try { globalThis[key] = JSON.stringify(report); } catch (_) {} };
              if (!report.platformAvailabilityMethod) { finish(); return true; }
              Promise.resolve().then(() =>
                pk.isUserVerifyingPlatformAuthenticatorAvailable()
              ).then(value => {
                report.platformAuthenticatorAvailable = value === true;
                finish();
              }).catch(error => {
                report.platformAvailabilityError = error && error.name ? error.name : "UnknownError";
                finish();
              });
              return true;
            })()
        """.trimIndent()
        webView.evaluateJavascript(script) {
            var attempts = 0
            fun readResult() {
                if (!webView.isAttachedToWindow) return
                webView.evaluateJavascript(
                    "globalThis[${JSONObject.quote(resultKey)}] || null"
                ) { encoded ->
                    val value = try {
                        if (encoded == null || encoded == "null") null
                        else org.json.JSONTokener(encoded).nextValue() as? String
                    } catch (_: Exception) { null }
                    if (value != null) {
                        recordVoidEvent("Void WebView WebAuthn async capability probe: " + value)
                    } else if (++attempts < 30) {
                        webView.postDelayed({ readResult() }, 150L)
                    } else {
                        recordVoidEvent("Void WebView WebAuthn async capability probe: timed out")
                    }
                }
            }
            webView.postDelayed({ readResult() }, 150L)
        }
    }

    private fun recordVoidEvent(message: String) {
        try {
            val store = getSharedPreferences("rustite_dev_console", MODE_PRIVATE)
            if (!store.getBoolean("event_logging", true)) return
            val logs = JSONArray(store.getString("entries", "[]") ?: "[]")
            val safe = RustiteLogSanitizer.sanitize(message)
            logs.put(JSONObject().put("time", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date()))
                .put("level", "INFO").put("source", "Void").put("detail", safe.take(4000)))
            val trimmed = JSONArray()
            for (i in maxOf(0, logs.length() - 250) until logs.length()) trimmed.put(logs.getJSONObject(i))
            store.edit().putString("entries", trimmed.toString()).apply()
        } catch (_: Exception) { }
    }


    private fun promptWorkspacePassword(uri: android.net.Uri, exporting: Boolean) {
        val password = EditText(this).apply {
            hint = "Workspace password (8+ characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val confirmation = EditText(this).apply {
            hint = "Confirm password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(16), dp(12), dp(16), dp(12))
            visibility = if (exporting) View.VISIBLE else View.GONE
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(password)
            addView(confirmation)
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(if (exporting) "Encrypt Void workspace" else "Unlock Void workspace")
            .setMessage(if (exporting) "Choose a password. Rustite cannot recover it if you lose it." else "Enter the password used when this .void file was exported.")
            .setView(fields)
            .setPositiveButton(if (exporting) "Encrypt & save" else "Decrypt & import", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val secret = password.text.toString().toCharArray()
                if (secret.size < 8 || (exporting && password.text.toString() != confirmation.text.toString())) {
                    Toast.makeText(this, if (secret.size < 8) "Use at least 8 characters." else "Passwords do not match.", Toast.LENGTH_SHORT).show()
                    secret.fill('\u0000')
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (exporting) exportWorkspace(uri, secret) else importWorkspace(uri, secret)
            }
        }
        dialog.show()
    }

    private fun exportWorkspace(uri: android.net.Uri, password: CharArray) {
        // Snapshot mutable UI state on the main thread, then perform archive IO in the background.
        val snapshot = JSONArray()
        cards.values.forEach { item ->
            val copy = JSONObject(item.toString())
            if (copy.optString("type") == "web") {
                cardWebViews[copy.optString("id")]?.url?.let { copy.put("url", it) }
            }
            snapshot.put(copy)
        }
        val netSnapshot = JSONArray().apply { nets.values.forEach { put(JSONObject(it.toString())) } }
        val camera = JSONObject()
            .put("scale", boardScale.toDouble())
            .put("x", boardX.toDouble())
            .put("y", boardY.toDouble())
        Thread {
            try {
                contentResolver.openOutputStream(uri, "wt")?.use { output ->
                    VoidWorkspaceArchive.write(this, output, password, snapshot, netSnapshot, camera)
                } ?: throw IllegalStateException("Could not create the selected .void file.")
                runOnUiThread { Toast.makeText(this, "Encrypted .void workspace exported.", Toast.LENGTH_LONG).show() }
            } catch (error: Exception) {
                runOnUiThread { Toast.makeText(this, "Export failed: ${error.message ?: "unknown error"}", Toast.LENGTH_LONG).show() }
            } finally {
                password.fill('\u0000')
            }
        }.start()
    }

    private fun importWorkspace(uri: android.net.Uri, password: CharArray) {
        Thread {
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Could not read the selected file.")
                val workspace = VoidWorkspaceArchive.read(this, input, password)
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        VoidWorkspaceArchive.discard(workspace)
                        return@runOnUiThread
                    }
                    pendingWorkspaceImport = workspace
                    val dialog = android.app.AlertDialog.Builder(this)
                        .setTitle("Replace current Void board?")
                        .setMessage("The imported workspace contains ${workspace.cards.length()} cards. Your current board will be replaced only after confirmation. Website sign-ins are not included in the file.")
                        .setNegativeButton("Cancel") { _, _ -> discardPendingWorkspace(workspace) }
                        .setPositiveButton("Replace board") { _, _ ->
                            if (pendingWorkspaceImport === workspace) pendingWorkspaceImport = null
                            applyImportedWorkspace(workspace)
                        }
                        .setOnCancelListener { discardPendingWorkspace(workspace) }
                        .create()
                    dialog.show()
                }
            } catch (error: Exception) {
                runOnUiThread { Toast.makeText(this, "Import failed: ${error.message ?: "unknown error"}", Toast.LENGTH_LONG).show() }
            } finally {
                password.fill('\u0000')
            }
        }.start()
    }

    private fun discardPendingWorkspace(workspace: VoidWorkspaceArchive.Workspace) {
        if (pendingWorkspaceImport === workspace) pendingWorkspaceImport = null
        VoidWorkspaceArchive.discard(workspace)
    }

    private fun applyImportedWorkspace(workspace: VoidWorkspaceArchive.Workspace) {
        webViews.forEach { web -> try { web.stopLoading(); web.destroy() } catch (_: Exception) { } }
        webViews.clear()
        cardWebViews.clear()
        cards.clear()
        cardViews.clear()
        nets.clear()
        board.removeAllViews()
        board.addView(connectorLayer, FrameLayout.LayoutParams(-1, -1))
        for (i in 0 until workspace.cards.length()) {
            val item = workspace.cards.optJSONObject(i) ?: continue
            val id = item.optString("id").ifBlank { UUID.randomUUID().toString() }
            val x = item.optDouble("x", 2260.0).toFloat()
            val y = item.optDouble("y", 2260.0).toFloat()
            val w = item.optInt("w", 420).coerceAtLeast(240)
            val h = item.optInt("h", 540).coerceAtLeast(180)
            when (item.optString("type")) {
                "web" -> addWebsite(item.optString("url"), id, x, y, w, h,
                    item.optString("dockerId").takeIf { it.isNotBlank() })
                "docker" -> addDocker(id, x, y, item.optString("name", "Docker"), w, h)
                "note" -> {
                    val images = item.optJSONArray("images")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                    addNote(id, x, y, w, h, item.optString("text"), images)
                }
                "image" -> addImageCard(item.optString("uri"), id, x, y, w, h)
            }
            item.optString("netId").takeIf { it.isNotBlank() }?.let { cards[id]?.put("netId", it) }
            if (item.has("rigid")) cards[id]?.put("rigid", item.optBoolean("rigid"))
        }
        for (i in 0 until workspace.nets.length()) {
            val net = workspace.nets.optJSONObject(i) ?: continue
            val members = net.optJSONArray("members") ?: JSONArray()
            val valid = JSONArray()
            for (j in 0 until members.length()) if (cards.containsKey(members.optString(j))) valid.put(members.optString(j))
            if (valid.length() > 1) {
                val copy = JSONObject(net.toString()).put("members", valid)
                nets[copy.optString("id")] = copy
                for (j in 0 until valid.length()) cards[valid.optString(j)]?.put("netId", copy.optString("id"))
            }
        }
        boardScale = workspace.camera.optDouble("scale", 1.0).toFloat().coerceIn(.35f, 3f)
        boardX = workspace.camera.optDouble("x", viewport.width / 2f - dp(2500).toDouble()).toFloat()
        boardY = workspace.camera.optDouble("y", viewport.height / 2f - dp(2500).toDouble()).toFloat()
        centered = true
        applyBoardTransform()
        connectorLayer.invalidate()
        saveBoard()
        val pendingStore = getSharedPreferences("rustite_void", MODE_PRIVATE)
        pendingStore.getString("pending_open_path", null)?.let { java.io.File(it).delete() }
        pendingStore.edit().remove("pending_open_path").apply()
        Toast.makeText(this, "Void workspace imported.", Toast.LENGTH_LONG).show()
    }

    private fun showVoidMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add("Find a card").setOnMenuItemClickListener { showTeleportPicker(); true }
        menu.menu.add("Fit all cards to screen").setOnMenuItemClickListener { fitAllCards(); true }
        menu.menu.add("Zoom in").setOnMenuItemClickListener { zoomBoard(1.2f); true }
        menu.menu.add("Zoom out").setOnMenuItemClickListener { zoomBoard(1f / 1.2f); true }
        menu.menu.add("Reset view").setOnMenuItemClickListener {
            boardScale = 1f
            boardX = viewport.width / 2f - dp(2500)
            boardY = viewport.height / 2f - dp(2500)
            applyBoardTransform()
            saveBoard()
            true
        }
        menu.menu.add("Save workspace").setOnMenuItemClickListener {
            saveBoard()
            Toast.makeText(this, "Void workspace saved", Toast.LENGTH_SHORT).show()
            true
        }
        menu.menu.add("Export .void workspace").setOnMenuItemClickListener {
            exportWorkspacePicker.launch("Void-Workspace.void")
            true
        }
        menu.menu.add("Import .void workspace").setOnMenuItemClickListener {
            importWorkspacePicker.launch(arrayOf("application/vnd.rustite.void", "application/octet-stream", "*/*"))
            true
        }
        menu.menu.add("Rustite Authenticator").setOnMenuItemClickListener {
            startActivity(Intent(this, RustiteAuthenticatorActivity::class.java))
            true
        }
        menu.menu.add("Rustite Sentinel · Security Centre").setOnMenuItemClickListener {
            startActivity(Intent(this, RustiteSentinelActivity::class.java))
            true
        }
        menu.menu.add("Storage & cache").setOnMenuItemClickListener { showStorageManager(); true }
        menu.menu.add("Settings & updates").setOnMenuItemClickListener {
            startActivity(Intent(this, MainActivity::class.java)
                .putExtra("rustite_open_browser", true)
                .putExtra("rustite_open_settings", true))
            true
        }
        menu.menu.add("Open browser mode").setOnMenuItemClickListener { openBrowserMode(); true }
        menu.show()
    }

    private fun openBrowserMode() {
        startActivity(Intent(this, MainActivity::class.java)
            .putExtra("rustite_open_browser", true))
    }

    private fun showStorageManager() {
        val measuring = android.app.AlertDialog.Builder(this)
            .setTitle("Void · Storage & cache")
            .setMessage("Measuring Rustite storage…")
            .setNegativeButton("Close", null)
            .create()
        measuring.show()
        Thread {
            val report = try {
                RustiteStorageManager.measure(this)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || !measuring.isShowing) return@runOnUiThread
                measuring.dismiss()
                if (report == null) {
                    Toast.makeText(this, "Could not measure storage right now.", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Void · Storage & cache")
                    .setMessage(
                        "CACHE DIRECTORIES\n" +
                        "Android internal cache: ${RustiteStorageManager.formatBytes(report.internalCacheBytes)}\n" +
                        "External cache: ${RustiteStorageManager.formatBytes(report.externalCacheBytes)}\n\n" +
                        "BROWSER ENGINE DATA (Android may count this as App data)\n" +
                        "GeckoView profile: ${RustiteStorageManager.formatBytes(report.geckoProfileBytes)}\n" +
                        "Android WebView data: ${RustiteStorageManager.formatBytes(report.webViewDataBytes)}\n" +
                        "WebView resource cache: ${RustiteStorageManager.formatBytes(report.websiteResourceCacheBytes)}\n\n" +
                        "OTHER RUSTITE DATA\n" +
                        "Other app files: ${RustiteStorageManager.formatBytes(report.otherFilesBytes)}\n" +
                        "Databases: ${RustiteStorageManager.formatBytes(report.databaseBytes)}\n" +
                        "Preferences: ${RustiteStorageManager.formatBytes(report.sharedPreferencesBytes)}\n\n" +
                        "Browser profile totals include a mixture of persistent website data and engine-managed resources. Rustite does not move or automatically purge these profiles because doing so could remove sign-ins, site databases, or browsing state. The measurements are read-only and may overlap: the WebView resource cache is included in WebView data."
                    )
                    .setPositiveButton("Clear website resource cache") { _, _ ->
                        val reclaimed = RustiteStorageManager.clearWebsiteResourceCache(
                            this, webViews.firstOrNull(), report.websiteResourceCacheBytes
                        )
                        Toast.makeText(this, "Requested WebView cache clear. Previously measured: ${RustiteStorageManager.formatBytes(reclaimed)}. Sign-ins and user data were kept.", Toast.LENGTH_LONG).show()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }.start()
    }

    private fun zoomBoard(factor: Float) {
        val cx = viewport.width / 2f
        val cy = viewport.height / 2f
        val old = boardScale
        boardScale = (boardScale * factor).coerceIn(.35f, 3f)
        val ratio = boardScale / old
        boardX = cx - (cx - boardX) * ratio
        boardY = cy - (cy - boardY) * ratio
        applyBoardTransform()
        saveBoard()
    }

    private fun showTeleportPicker() {
        if (cards.isEmpty()) {
            Toast.makeText(this, "Add a website or note first", Toast.LENGTH_SHORT).show()
            return
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(8))
        }
        val search = EditText(this).apply {
            hint = "Search websites, notes, images, or Docker names"
            setSingleLine(true)
            textSize = 14f
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(panel, 12)
        }
        container.addView(search, LinearLayout.LayoutParams(-1, dp(48)))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(rows)
        }, LinearLayout.LayoutParams(-1, dp(390)).apply { topMargin = dp(10) })
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Find a card · ${cards.size}")
            .setView(container)
            .setNegativeButton("Close", null)
            .create()
        fun renderMatches(query: String = "") {
            rows.removeAllViews()
            val needle = query.trim().lowercase(Locale.ROOT)
            val matches = cards.values.filter { item ->
                val type = item.optString("type")
                val url = item.optString("url")
                val label = when (type) {
                    "web" -> android.net.Uri.parse(url).host.orEmpty() + " " + url
                    "docker" -> item.optString("name", "Docker")
                    "note" -> item.optString("text")
                    "image" -> item.optString("uri")
                    else -> type
                }
                needle.isBlank() || label.lowercase(Locale.ROOT).contains(needle)
            }
            if (matches.isEmpty()) {
                rows.addView(TextView(this).apply {
                    text = "No cards match that search."
                    textSize = 13f
                    setTextColor(Color.LTGRAY)
                    setPadding(dp(8), dp(18), dp(8), dp(18))
                })
            }
            matches.forEach { item ->
                val id = item.optString("id")
                val type = item.optString("type")
                val label = when (type) {
                    "web" -> android.net.Uri.parse(item.optString("url")).host ?: item.optString("url")
                    "docker" -> item.optString("name", "Docker")
                    "note" -> item.optString("text").lineSequence().firstOrNull()?.take(48)?.ifBlank { "Untitled note" } ?: "Untitled note"
                    "image" -> "Image card"
                    else -> "Card"
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = rounded(Color.rgb(27, 30, 40), 11)
                    addView(TextView(this@VoidActivity).apply {
                        text = when (type) { "web" -> "🌐"; "docker" -> "▣"; "image" -> "▧"; else -> "✎" }
                        textSize = 18f
                        setTextColor(fg)
                    }, LinearLayout.LayoutParams(dp(32), dp(42)))
                    addView(TextView(this@VoidActivity).apply {
                        text = label
                        textSize = 13f
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(fg)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(TextView(this@VoidActivity).apply {
                        text = "GO  ›"
                        textSize = 11f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(accent)
                    })
                    setOnClickListener {
                        teleportTo(id)
                        saveBoard()
                        dialog.dismiss()
                    }
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderMatches(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        renderMatches()
        dialog.show()
    }

    private fun fitAllCards() {
        if (cards.isEmpty() || cardViews.isEmpty() || viewport.width <= 0 || viewport.height <= 0) {
            boardScale = 1f
            boardX = viewport.width / 2f - dp(2500)
            boardY = viewport.height / 2f - dp(2500)
            applyBoardTransform()
            saveBoard()
            return
        }
        val visibleCards = cardViews.values
        val left = visibleCards.minOf { it.x }
        val top = visibleCards.minOf { it.y }
        val right = visibleCards.maxOf { it.x + (it.width.takeIf { width -> width > 0 } ?: it.layoutParams.width) }
        val bottom = visibleCards.maxOf { it.y + (it.height.takeIf { height -> height > 0 } ?: it.layoutParams.height) }
        val contentWidth = (right - left).coerceAtLeast(dp(240).toFloat())
        val contentHeight = (bottom - top).coerceAtLeast(dp(180).toFloat())
        val padding = dp(42).toFloat()
        val horizontalScale = (viewport.width - padding * 2f) / contentWidth
        val verticalScale = (viewport.height - padding * 2f) / contentHeight
        boardScale = min(horizontalScale, verticalScale).coerceIn(.35f, 3f)
        boardX = (viewport.width - contentWidth * boardScale) / 2f - left * boardScale
        boardY = (viewport.height - contentHeight * boardScale) / 2f - top * boardScale
        applyBoardTransform()
        saveBoard()
    }

    private fun teleportTo(id: String) {
        val target = cardViews[id] ?: return
        boardX = viewport.width / 2f - (target.x + target.width / 2f) * boardScale
        boardY = viewport.height / 2f - (target.y + target.height / 2f) * boardScale
        applyBoardTransform()
    }
    private fun applyBoardTransform() {
        // Camera coordinates are measured from the board origin, not its default center pivot.
        board.pivotX = 0f
        board.pivotY = 0f
        board.translationX = boardX
        board.translationY = boardY
        board.scaleX = boardScale
        board.scaleY = boardScale
    }

    private fun toolButton(label: String, action: (View) -> Unit) = Button(this).apply {
        text = label
        textSize = 10f
        isAllCaps = false
        setTextColor(fg)
        background = rounded(panel, 12)
        minWidth = dp(42)
        setPadding(dp(7), 0, dp(7), 0)
        setOnClickListener { action(it) }
    }

    private fun promptWebsite(x: Float = 2260f, y: Float = 2260f, dockerId: String? = null) {
        val field = EditText(this).apply {
            hint = "Website address or search"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setTextColor(fg)
            setHintTextColor(Color.LTGRAY)
        }
        android.app.AlertDialog.Builder(this).setTitle("Pin a live website")
            .setView(field)
            .setPositiveButton("Pin") { _, _ ->
                val raw = field.text.toString().trim()
                if (raw.isNotBlank()) {
                    val url = if (raw.contains(" ") || !raw.contains(".")) "https://www.google.com/search?q=" + android.net.Uri.encode(raw)
                    else if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
                    val websiteId = UUID.randomUUID().toString()
                    addWebsite(url, id = websiteId, x = x, y = y, dockerId = dockerId)
                    if (dockerId != null && cards.containsKey(dockerId)) connectItems(websiteId, dockerId)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun addWebsite(url: String, id: String = UUID.randomUUID().toString(), x: Float = 2260f, y: Float = 2260f, w: Int = 420, h: Int = 540, dockerId: String? = null) {
        recordVoidEvent("Website card created: " + android.net.Uri.parse(url).host.orEmpty())
        val card = makeCard(id, "WEB", x, y, w, h)
        val header = card.first.getChildAt(0) as LinearLayout
        val addressField = EditText(this).apply {
            setSingleLine(true)
            textSize = 11f
            setTextColor(fg)
            setHintTextColor(Color.LTGRAY)
            hint = "Enter address"
            setPadding(dp(7), 0, dp(7), 0)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setText(url)
            background = rounded(Color.rgb(20, 22, 30), 7)
        }
        (header.getChildAt(0).layoutParams as LinearLayout.LayoutParams).apply {
            width = dp(24)
            weight = 0f
        }
        (header.getChildAt(0) as TextView).text = if (dockerId != null) "▣" else "◉"
        header.addView(addressField, 1, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
            marginEnd = dp(5)
        })
        var detectedQrPayload: String? = null
        lateinit var qrActionButton: Button
        qrActionButton = toolButton("QR") {
            val payload = detectedQrPayload
            if (!payload.isNullOrBlank()) {
                if (payload.startsWith("otpauth://", ignoreCase = true)) {
                    try {
                        OtpAuthUriParser.parse(payload)
                        startActivity(Intent(this@VoidActivity, RustiteAuthenticatorActivity::class.java)
                            .putExtra(RustiteAuthenticatorActivity.EXTRA_PROVISIONING_URI, payload))
                    } catch (error: Exception) {
                        Toast.makeText(this@VoidActivity, error.message ?: "Unsupported authenticator QR.", Toast.LENGTH_LONG).show()
                    }
                } else {
                    val target = try { android.net.Uri.parse(payload) } catch (_: Exception) { null }
                    if (target != null && target.scheme in listOf("http", "https") &&
                        !target.host.isNullOrBlank() && target.userInfo.isNullOrBlank()
                    ) {
                        android.app.AlertDialog.Builder(this@VoidActivity)
                            .setTitle("Open QR link as a Void card?")
                            .setMessage("Destination:\n${target.host}\n\nOpen this website in a new Void card?")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Open card") { _, _ ->
                                addWebsite(target.toString(), x = card.first.x + dp(38), y = card.first.y + dp(38), dockerId = dockerId)
                            }.show()
                    } else {
                        Toast.makeText(this@VoidActivity, "This QR code is not a supported website or authenticator setup.", Toast.LENGTH_LONG).show()
                    }
                }
                detectedQrPayload = null
                qrActionButton.visibility = View.GONE
            }
        }.apply { visibility = View.GONE }
        header.addView(qrActionButton, 2, LinearLayout.LayoutParams(dp(44), dp(34)))

        fun scanQrInWebsite(view: WebView, expectedUrl: String? = view.url) {
            if (expectedUrl.isNullOrBlank() || view.url != expectedUrl || isFinishing || isDestroyed) return
            view.evaluateJavascript(RustiteQrPageDetector.SCAN_PAGE_SCRIPT) { raw ->
                val found = RustiteQrPageDetector.decodeResults(raw).firstOrNull()
                if (found != null && view.url == expectedUrl && !isFinishing && !isDestroyed) {
                    detectedQrPayload = found
                    qrActionButton.visibility = View.VISIBLE
                }
            }
        }
        if (dockerId != null && !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            card.second.addView(TextView(this).apply {
                text = "This WebView provider does not support isolated Docker profiles. Update Android System WebView. No page was loaded in the shared profile."
                textSize = 12f
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }, LinearLayout.LayoutParams(-1, -1))
            installCardDropTargets(card.first)
            board.addView(card.first)
            cardViews[id] = card.first
            cards[id] = JSONObject().put("id", id).put("type", "web").put("url", url)
                .put("dockerId", dockerId).put("x", x).put("y", y).put("w", w).put("h", h)
            saveBoard()
            Toast.makeText(this, "Docker isolation is unavailable in the installed WebView provider.", Toast.LENGTH_LONG).show()
            return
        }
        var pageProgress: ProgressBar? = null
        var updateNavigationButtons: () -> Unit = {}
        val web = WebView(this).apply {
            if (dockerId != null) WebViewCompat.setProfile(this, dockerProfileName(dockerId))
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = prefs.getBoolean("javascript", true)
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(true)
            settings.loadsImagesAutomatically = prefs.getBoolean("load_images", true)
            settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            // Match the normal Rustite browser's standard/desktop identity preference.
            val defaultAgent = android.webkit.WebSettings.getDefaultUserAgent(this@VoidActivity)
            settings.userAgentString = if (prefs.getBoolean("desktop", false)) defaultAgent.replace(" Mobile", "") else defaultAgent
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            run {
                settings.allowFileAccessFromFileURLs = false
                settings.allowUniversalAccessFromFileURLs = false
            }
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.safeBrowsingEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            val webAuthnSupportEnabled = RustiteWebAuth.enable(this)
            recordVoidEvent("Android WebView WebAuthn app-domain support enabled: $webAuthnSupportEnabled")
            // Rustite WebViews share Android's app-wide CookieManager.
            val profileCookies = if (dockerId != null) WebViewCompat.getProfile(this).cookieManager
                else CookieManager.getInstance()
            profileCookies.setAcceptCookie(true)
            profileCookies.setAcceptThirdPartyCookies(
                this, !prefs.getBoolean("block_third_party_cookies", true)
            )
            webViewClient = object : WebViewClient() {
                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                    handleExternalUri(url)

                override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean =
                    handleExternalUri(request?.url?.toString())

                @Suppress("DEPRECATION")
                override fun onReceivedSslError(
                    view: WebView?,
                    handler: android.webkit.SslErrorHandler?,
                    error: android.net.http.SslError?
                ) {
                    recordVoidEvent("Blocked TLS certificate error in Void WebView")
                    handler?.cancel()
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: android.webkit.RenderProcessGoneDetail
                ): Boolean {
                    val failedUrl = view.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: url
                    val previous = cards[id]
                    val savedX = previous?.optDouble("x", x.toDouble())?.toFloat() ?: x
                    val savedY = previous?.optDouble("y", y.toDouble())?.toFloat() ?: y
                    val savedWidth = previous?.optInt("w", w) ?: w
                    val savedHeight = previous?.optInt("h", h) ?: h
                    val savedNetId = previous?.optString("netId").orEmpty()
                    val savedDockerId = previous?.optString("dockerId")?.takeIf { it.isNotBlank() }
                    val hadRigidSetting = previous?.has("rigid") == true
                    val savedRigid = previous?.optBoolean("rigid", true) ?: true

                    destroyPopupsForCard(id)
                    webViews.remove(view)
                    cardWebViews.remove(id)
                    (view.parent as? ViewGroup)?.removeView(view)
                    try { view.stopLoading() } catch (_: Exception) { }
                    view.destroy()

                    card.second.removeAllViews()
                    card.second.addView(TextView(this@VoidActivity).apply {
                        text = if (detail.didCrash()) {
                            "This website stopped responding. Your Void card and its saved position are preserved."
                        } else {
                            "This website renderer was reclaimed by Android. Your Void card is preserved."
                        }
                        textSize = 12f
                        setTextColor(Color.LTGRAY)
                        gravity = Gravity.CENTER
                        setPadding(dp(14), dp(14), dp(14), dp(14))
                    }, LinearLayout.LayoutParams(-1, 0, 1f))
                    card.second.addView(toolButton("Restore website") {
                        val oldShell = cardViews[id]
                        (oldShell?.parent as? ViewGroup)?.removeView(oldShell)
                        cardViews.remove(id)
                        addWebsite(failedUrl, id, savedX, savedY, savedWidth, savedHeight, savedDockerId)
                        cards[id]?.let { restored ->
                            if (savedNetId.isNotBlank()) restored.put("netId", savedNetId)
                            if (hadRigidSetting) restored.put("rigid", savedRigid)
                        }
                        connectorLayer.invalidate()
                        saveBoard()
                    }, LinearLayout.LayoutParams(-1, dp(44)).apply {
                        setMargins(dp(10), dp(8), dp(10), dp(10))
                    })
                    recordVoidEvent("Website renderer stopped for card $id; recovery control displayed")
                    return true
                }

                override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                    updateNavigationButtons()
                    detectedQrPayload = null
                    qrActionButton.visibility = View.GONE
                    super.onPageStarted(view, pageUrl, favicon)
                }

                override fun doUpdateVisitedHistory(view: WebView?, pageUrl: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, pageUrl, isReload)
                    updateNavigationButtons()
                    val cleanUrl = pageUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    if (cleanUrl != null && cards[id]?.optString("url") != cleanUrl) {
                        cards[id]?.put("url", cleanUrl)
                        saveBoard()
                    }
                }

                override fun onPageFinished(view: WebView, pageUrl: String?) {
                    super.onPageFinished(view, pageUrl)
                    updateNavigationButtons()
                    val cleanUrl = pageUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    if (cleanUrl != null && cards[id]?.optString("url") != cleanUrl) {
                        cards[id]?.put("url", cleanUrl)
                        saveBoard()
                    }
                    if (!addressField.hasFocus() && !pageUrl.isNullOrBlank()) addressField.setText(pageUrl)
                    // Retry as lazy images and SVG assets arrive; later scrolls trigger another scan.
                    listOf(900L, 1900L, 3400L).forEach { delay ->
                        view.postDelayed({ scanQrInWebsite(view, pageUrl) }, delay)
                    }
                    if (pageUrl?.contains("auth.openai.com", ignoreCase = true) == true) {
                        probeVoidWebAuthnCapabilities(view)
                    }
                    // Restore focus after navigation so forms remain usable on later pages.
                    view.post {
                        view.isFocusable = true
                        view.isFocusableInTouchMode = true
                        view.requestFocus(View.FOCUS_DOWN)
                        view.requestFocusFromTouch()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    pageProgress?.let { bar ->
                        bar.progress = newProgress
                        bar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                    }
                    super.onProgressChanged(view, newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    super.onReceivedTitle(view, title)
                    if (!title.isNullOrBlank()) {
                        (header.getChildAt(0) as? TextView)?.contentDescription = "Website card: " + title.take(100)
                    }
                }

                override fun onShowFileChooser(
                    view: WebView?,
                    callback: android.webkit.ValueCallback<Array<android.net.Uri>>?,
                    params: FileChooserParams?
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = callback
                    return try {
                        webFilePicker.launch("*/*")
                        true
                    } catch (_: Exception) {
                        fileChooserCallback = null
                        callback?.onReceiveValue(null)
                        false
                    }
                }

                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                    runOnUiThread {
                        val allowedResources = request.resources.filter { resource ->
                            resource == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE ||
                                resource == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE
                        }
                        if (allowedResources.isEmpty()) {
                            request.deny()
                            return@runOnUiThread
                        }

                        // Android runtime permission is only the OS-level gate.
                        // Every website origin must separately receive explicit consent.
                        pendingWebPermission?.takeIf { it !== request }?.deny()
                        pendingWebPermission = request
                        val origin = request.origin
                        val originLabel = origin.host ?: origin.toString()
                        val requestedNames = buildList {
                            if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE in allowedResources) add("camera")
                            if (android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE in allowedResources) add("microphone")
                        }.joinToString(" and ")

                        android.app.AlertDialog.Builder(this@VoidActivity)
                            .setTitle("Allow website access?")
                            .setMessage("$originLabel wants to use your $requestedNames. Rustite will only grant the resources you approve for this request.")
                            .setNegativeButton("Deny") { _, _ ->
                                if (pendingWebPermission === request) pendingWebPermission = null
                                request.deny()
                            }
                            .setPositiveButton("Continue") { _, _ ->
                                if (pendingWebPermission !== request) {
                                    request.deny()
                                    return@setPositiveButton
                                }
                                val missing = allowedResources.mapNotNull { resource ->
                                    when (resource) {
                                        android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                                            android.Manifest.permission.CAMERA
                                        android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                                            android.Manifest.permission.RECORD_AUDIO
                                        else -> null
                                    }
                                }.distinct().filter {
                                    checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                }
                                if (missing.isEmpty()) {
                                    pendingWebPermission = null
                                    request.grant(allowedResources.toTypedArray())
                                } else {
                                    webPermissionLauncher.launch(missing.toTypedArray())
                                }
                            }
                            .setOnCancelListener {
                                if (pendingWebPermission === request) pendingWebPermission = null
                                request.deny()
                            }
                            .show()
                    }
                }

                override fun onPermissionRequestCanceled(request: android.webkit.PermissionRequest) {
                    if (pendingWebPermission === request) pendingWebPermission = null
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    if (!isUserGesture) return false
                    val parentWeb = view ?: return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    // Route popup-window links into this card's existing page instead
                    // of silently dropping window.open()/target=_blank navigation.
                    val popup = WebView(this@VoidActivity)
                    webViews.add(popup)
                    popupWebViewsByCard.getOrPut(id) { mutableSetOf() }.add(popup)
                    if (dockerId != null) WebViewCompat.setProfile(popup, dockerProfileName(dockerId))
                    RustiteWebAuth.enable(popup)
                    popup.settings.javaScriptEnabled = parentWeb.settings.javaScriptEnabled
                    popup.settings.domStorageEnabled = true
                    popup.settings.allowFileAccess = false
                    popup.settings.allowContentAccess = false
                    popup.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    popup.settings.safeBrowsingEnabled = true
                    popup.settings.javaScriptCanOpenWindowsAutomatically = false
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView?, request: android.webkit.WebResourceRequest?): Boolean =
                            routePopupNavigation(request?.url?.toString(), parentWeb, popup, id)

                        @Suppress("DEPRECATION")
                        override fun shouldOverrideUrlLoading(v: WebView?, target: String?): Boolean =
                            routePopupNavigation(target, parentWeb, popup, id)

                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: android.webkit.RenderProcessGoneDetail
                        ): Boolean {
                            destroyPopupWebView(id, popup)
                            return true
                        }
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }
            }
            loadUrl(url)
        }
        addressField.setOnEditorActionListener { field, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)) {
                val raw = field.text.toString().trim()
                if (raw.isNotBlank()) {
                    val target = if (raw.contains(" ") || !raw.contains(".")) {
                        "https://www.google.com/search?q=" + android.net.Uri.encode(raw)
                    } else if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
                    cards[id]?.put("url", target)
                    web.loadUrl(target)
                    saveBoard()
                }
                val manager = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                manager.hideSoftInputFromWindow(field.windowToken, 0)
                field.clearFocus()
                true
            } else false
        }
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        webViews.add(web)
        cardWebViews[id] = web
        pageProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(45, 45, 55))
            visibility = View.GONE
        }
        card.second.addView(pageProgress!!, LinearLayout.LayoutParams(-1, dp(3)))
        val navigationBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(3), dp(5), dp(3))
            setBackgroundColor(Color.rgb(21, 23, 31))
        }
        var backButton: Button? = null
        var forwardButton: Button? = null
        backButton = toolButton("‹") { if (web.canGoBack()) web.goBack() }.apply {
            contentDescription = "Go back"
            isEnabled = false
            alpha = .38f
        }
        forwardButton = toolButton("›") { if (web.canGoForward()) web.goForward() }.apply {
            contentDescription = "Go forward"
            isEnabled = false
            alpha = .38f
        }
        updateNavigationButtons = {
            backButton?.let { it.isEnabled = web.canGoBack(); it.alpha = if (it.isEnabled) 1f else .38f }
            forwardButton?.let { it.isEnabled = web.canGoForward(); it.alpha = if (it.isEnabled) 1f else .38f }
        }
        navigationBar.addView(backButton!!, LinearLayout.LayoutParams(dp(42), dp(36)).apply { rightMargin = dp(4) })
        navigationBar.addView(forwardButton!!, LinearLayout.LayoutParams(dp(42), dp(36)).apply { rightMargin = dp(4) })
        navigationBar.addView(toolButton("↻") { web.reload() }.apply {
            contentDescription = "Reload website card"
        }, LinearLayout.LayoutParams(dp(42), dp(36)).apply { rightMargin = dp(4) })
        navigationBar.addView(toolButton("↗") {
            val target = web.url.orEmpty()
            if (classifyVoidNavigation(target) == VoidNavigationKind.WEB) {
                startActivity(Intent(this@VoidActivity, MainActivity::class.java)
                    .putExtra("rustite_open_browser", true)
                    .putExtra("rustite_open_url", target))
            }
        }.apply { contentDescription = "Open in regular browser" },
            LinearLayout.LayoutParams(dp(42), dp(36)))
        card.second.addView(navigationBar, LinearLayout.LayoutParams(-1, dp(42)))

        var refreshStartX = 0f
        var refreshStartY = 0f
        var refreshStartedInTopQuarter = false
        var refreshStartedAtPageTop = false
        var qrTapCount = 0
        var lastQrTapAt = 0L
        var lastQrTapX = 0f
        var lastQrTapY = 0f
        web.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    web.requestFocus()
                    refreshStartX = event.rawX
                    refreshStartY = event.rawY
                    val cardLocation = IntArray(2)
                    card.first.getLocationOnScreen(cardLocation)
                    val touchYInCard = event.rawY - cardLocation[1]
                    refreshStartedInTopQuarter =
                        card.first.height > 0 && touchYInCard in 0f..(card.first.height * 0.25f)
                    refreshStartedAtPageTop = !view.canScrollVertically(-1)
                }
                MotionEvent.ACTION_UP -> {
                    val pullDistance = event.rawY - refreshStartY
                    val horizontalDistance = kotlin.math.abs(event.rawX - refreshStartX)
                    val mostlyVertical = horizontalDistance <= max(dp(48).toFloat(), pullDistance * 0.5f)
                    if (refreshStartedInTopQuarter && refreshStartedAtPageTop &&
                        pullDistance > dp(90) && mostlyVertical && !view.canScrollVertically(-1)) {
                        view.post { (view as? WebView)?.reload() }
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastQrTapAt <= 520L &&
                        kotlin.math.abs(event.x - lastQrTapX) <= dp(48) &&
                        kotlin.math.abs(event.y - lastQrTapY) <= dp(48)) {
                        qrTapCount++
                    } else qrTapCount = 1
                    lastQrTapAt = now
                    lastQrTapX = event.x
                    lastQrTapY = event.y
                    if (qrTapCount >= 3) {
                        qrTapCount = 0
                        val script = RustiteQrPageDetector.tripleTapScript(event.x / resources.displayMetrics.density, event.y / resources.displayMetrics.density)
                        web.evaluateJavascript(script) { raw ->
                            val dataUri = try { org.json.JSONTokener(raw ?: "").nextValue() as? String }
                                catch (_: Exception) { null }
                            val found = dataUri?.let(RustiteQrPageDetector::decodeDataUri)
                            if (found != null && !isFinishing && !isDestroyed) {
                                detectedQrPayload = found
                                qrActionButton.visibility = View.VISIBLE
                                Toast.makeText(this@VoidActivity, "QR code detected.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    if (kotlin.math.abs(event.rawY - refreshStartY) > dp(28) ||
                        kotlin.math.abs(event.rawX - refreshStartX) > dp(28)) {
                        web.postDelayed({ scanQrInWebsite(web) }, 350L)
                    }
                    refreshStartedInTopQuarter = false
                    refreshStartedAtPageTop = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    refreshStartedInTopQuarter = false
                    refreshStartedAtPageTop = false
                    qrTapCount = 0
                }
            }
            false
        }
        card.second.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        installCardDropTargets(card.first)
        board.addView(card.first)
        cardViews[id] = card.first
        cards[id] = JSONObject().put("id", id).put("type", "web").put("url", url)
            .put("x", x).put("y", y).put("w", w).put("h", h).apply {
                if (dockerId != null) put("dockerId", dockerId)
            }
        saveBoard()
    }

    private fun dockerProfileName(dockerId: String): String =
        "rustite_docker_" + dockerId.replace(Regex("[^A-Za-z0-9_]"), "").take(40)

    private fun supportsDockerProfiles(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    private fun addDocker(id: String = UUID.randomUUID().toString(), x: Float = 2260f, y: Float = 2260f,
                          name: String = "Docker", w: Int = 260, h: Int = 176) {
        val card = makeCard(id, "DOCKER", x, y, w, h)
        ((card.first.getChildAt(0) as? LinearLayout)?.getChildAt(0) as? TextView)?.text = "▣  $name"
        val connected = cards.values.count { it.optString("dockerId") == id }
        card.second.addView(TextView(this).apply {
            tag = "docker_summary_$id"
            text = "ISOLATED WEBSITE SPACE\n$connected website card(s) connected"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        card.second.addView(toolButton("＋ Website") {
            promptWebsite(card.first.x + dp(280), card.first.y, id)
        }, LinearLayout.LayoutParams(-1, dp(38)).apply {
            setMargins(dp(8), 0, dp(8), dp(7))
        })
        installCardDropTargets(card.first)
        board.addView(card.first)
        cardViews[id] = card.first
        cards[id] = JSONObject().put("id", id).put("type", "docker")
            .put("name", name).put("x", x).put("y", y).put("w", w).put("h", h)
        saveBoard()
        if (!supportsDockerProfiles()) {
            Toast.makeText(this, "Docker cards are ready, but isolated sign-ins require a newer Android System WebView.", Toast.LENGTH_LONG).show()
        }
    }

    private fun addNote(id: String = UUID.randomUUID().toString(), x: Float = 2760f, y: Float = 2380f,
                        w: Int = 300, h: Int = 260, content: String = "", imageUris: List<String> = emptyList()) {
        recordVoidEvent("Note card created")
        val card = makeCard(id, "NOTE", x, y, w, h)
        val imageStrip = LinearLayout(this).apply {
            tag = "note_images_$id"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val imageScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(imageStrip, ViewGroup.LayoutParams(-2, -2))
        }
        val addImage = toolButton("＋ Image") {
            pendingImageNoteId = id
            imagePicker.launch(arrayOf("image/*"))
        }
        card.second.addView(addImage, LinearLayout.LayoutParams(-1, dp(40)))
        card.second.addView(imageScroll, LinearLayout.LayoutParams(-1, dp(116)))
        renderNoteImages(id, imageStrip, JSONArray().apply { imageUris.forEach { put(it) } })
        val editor = EditText(this).apply {
            hint = "Write an idea…"
            setText(content)
            setTextColor(fg)
            setHintTextColor(Color.GRAY)
            textSize = 15f
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(Color.rgb(28, 29, 38))
            minLines = 5
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    cards[id]?.put("text", s?.toString().orEmpty())
                    saveBoard()
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        card.second.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        installCardDropTargets(card.first)
        board.addView(card.first)
        cardViews[id] = card.first
        cards[id] = JSONObject().put("id", id).put("type", "note").put("text", content)
            .put("images", JSONArray().apply { imageUris.forEach { put(it) } })
            .put("x", x).put("y", y).put("w", w).put("h", h)
        saveBoard()
    }

    private fun addImageCard(uri: String, id: String = UUID.randomUUID().toString(),
                             x: Float = 2660f, y: Float = 2260f, w: Int = 360, h: Int = 320) {
        recordVoidEvent("Image card created")
        val card = makeCard(id, "IMAGE", x, y, w, h)
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(Color.rgb(28, 29, 38))
            try { setImageURI(android.net.Uri.parse(uri)) } catch (_: Exception) { }
            contentDescription = "Pinned image"
        }
        card.second.addView(image, LinearLayout.LayoutParams(-1, -1))
        installCardDropTargets(card.first)
        board.addView(card.first)
        cardViews[id] = card.first
        cards[id] = JSONObject().put("id", id).put("type", "image").put("uri", uri)
            .put("x", x).put("y", y).put("w", w).put("h", h)
        connectorLayer.invalidate()
        saveBoard()
    }

    private fun renderNoteImages(noteId: String, strip: LinearLayout, uris: JSONArray) {
        strip.removeAllViews()
        for (i in 0 until uris.length()) {
            val raw = uris.optString(i)
            val uri = try { android.net.Uri.parse(raw) } catch (_: Exception) { continue }
            val image = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(104), dp(100)).apply {
                    marginEnd = dp(8)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackground(rounded(Color.rgb(38, 40, 50), 10))
                clipToOutline = true
                try { setImageURI(uri) } catch (_: Exception) { }
                contentDescription = "Note image. Long press to remove."
                setOnLongClickListener {
                    android.app.AlertDialog.Builder(this@VoidActivity)
                        .setMessage("Remove this image from the note?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ ->
                            val updated = JSONArray()
                            for (index in 0 until uris.length()) if (index != i) updated.put(uris.optString(index))
                            cards[noteId]?.put("images", updated)
                            renderNoteImages(noteId, strip, updated)
                            saveBoard()
                        }.show()
                    true
                }
            }
            strip.addView(image)
        }
    }

    private fun showCardMenu(anchor: View, id: String, kind: String, shell: View) {
        val menu = PopupMenu(this, anchor)
        if (kind == "DOCKER") {
            menu.menu.add("Add website to this Docker").setOnMenuItemClickListener {
                promptWebsite(shell.x + dp(280), shell.y, id)
                true
            }
            menu.menu.add("Rename Docker").setOnMenuItemClickListener {
                renameDocker(id)
                true
            }
            val attached = cards.values.count { it.optString("dockerId") == id }
            menu.menu.add("Connected websites: $attached").isEnabled = false
        } else if (kind == "WEB") {
            val web = cardWebViews[id]
            val dockerId = cards[id]?.optString("dockerId").orEmpty()
            if (dockerId.isNotBlank()) {
                val dockerName = cards[dockerId]?.optString("name", "Docker") ?: "Docker"
                menu.menu.add("Docker: $dockerName").isEnabled = false
                menu.menu.add("Disconnect from Docker").setOnMenuItemClickListener {
                    disconnectWebsiteFromDocker(id)
                    true
                }
            }
            menu.menu.add("Back").setOnMenuItemClickListener { if (web?.canGoBack() == true) web.goBack(); true }
            menu.menu.add("Forward").setOnMenuItemClickListener { if (web?.canGoForward() == true) web.goForward(); true }
            menu.menu.add("Reload").setOnMenuItemClickListener { web?.reload(); true }
            menu.menu.add("Open in regular browser").setOnMenuItemClickListener {
                val target = web?.url.orEmpty()
                if (classifyVoidNavigation(target) == VoidNavigationKind.WEB) {
                    startActivity(Intent(this, MainActivity::class.java)
                        .putExtra("rustite_open_browser", true)
                        .putExtra("rustite_open_url", target))
                }
                true
            }
            menu.menu.add("Copy address").setOnMenuItemClickListener {
                val url = web?.url.orEmpty()
                if (url.isNotBlank()) {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Website address", url))
                    Toast.makeText(this, "Address copied", Toast.LENGTH_SHORT).show()
                }
                true
            }
            menu.menu.add("Duplicate website").setOnMenuItemClickListener {
                web?.url?.let { addWebsite(it, x = shell.x + dp(36), y = shell.y + dp(36)) }
                true
            }
        } else if (kind == "NOTE") {
            menu.menu.add("Duplicate note").setOnMenuItemClickListener {                val text = cards[id]?.optString("text").orEmpty()
                val images = cards[id]?.optJSONArray("images")?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
                addNote(x = shell.x + dp(36), y = shell.y + dp(36), content = text, imageUris = images)
                true
            }
            menu.menu.add("Copy note text").setOnMenuItemClickListener {
                val text = cards[id]?.optString("text").orEmpty()
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Note", text))
                Toast.makeText(this, "Note copied", Toast.LENGTH_SHORT).show()
                true
            }
        } else if (kind == "IMAGE") {
            menu.menu.add("Open image").setOnMenuItemClickListener {
                cards[id]?.optString("uri")?.let { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse(it), "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                true
            }
        }
        if (cards[id]?.optString("netId").orEmpty().isNotBlank()) {
            menu.menu.add("Rename Void net").setOnMenuItemClickListener {
                renameNet(cards[id]?.optString("netId").orEmpty())
                true
            }
            val rigid = cards[id]?.optBoolean("rigid", true) ?: true
            menu.menu.add(if (rigid) "Disable net rigidity" else "Enable net rigidity")
                .setOnMenuItemClickListener {
                    cards[id]?.put("rigid", !rigid)
                    saveBoard()
                    Toast.makeText(
                        this,
                        if (rigid) "This card can now move independently" else "This card is rigidly attached to its net",
                        Toast.LENGTH_SHORT
                    ).show()
                    true
                }
        }
        menu.menu.add("Connect to…").setOnMenuItemClickListener {
            showConnectPicker(id)
            true
        }
        menu.menu.add("Delete").setOnMenuItemClickListener {
            if (cards[id]?.optString("type") == "docker" &&
                cards.values.any { it.optString("dockerId") == id }) {
                Toast.makeText(this, "Disconnect all website cards before deleting this Docker.", Toast.LENGTH_LONG).show()
                return@setOnMenuItemClickListener true
            }
            val attachedDockerId = cards[id]?.optString("dockerId").orEmpty()
            removeFromNet(id)
            cards.remove(id)
            destroyPopupsForCard(id)
            cardWebViews.remove(id)?.let { web ->
                web.stopLoading()
                webViews.remove(web)
                (web.parent as? ViewGroup)?.removeView(web)
                web.destroy()
            }
            (shell.parent as? ViewGroup)?.removeView(shell)
            cardViews.remove(id)
            if (attachedDockerId.isNotBlank()) updateDockerSummary(attachedDockerId)
            connectorLayer.invalidate()
            saveBoard()
            true
        }
        menu.show()
    }

    private fun makeCard(id: String, kind: String, x: Float, y: Float, width: Int, height: Int): Pair<LinearLayout, LinearLayout> {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(24, 26, 35), 15)
            elevation = dp(10).toFloat()
            clipToOutline = true
            this.x = x
            this.y = y
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(5), 0)
            setBackgroundColor(Color.rgb(34, 25, 33))
        }
        val title = TextView(this).apply {
            text = when (kind) { "WEB" -> "◉  LIVE WEBSITE"; "DOCKER" -> "▣  DOCKER"; "IMAGE" -> "▧  IMAGE"; else -> "✎  NOTE" }
            textSize = 10f
            letterSpacing = .08f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(42), 1f))
        header.addView(toolButton("⋮") { anchor -> showCardMenu(anchor, id, kind, shell) })
        shell.addView(header)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(28, 29, 38)) }
        shell.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val resize = TextView(this).apply {
            text = "◢"
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            setBackgroundColor(Color.rgb(34, 25, 33))
        }
        shell.addView(resize, LinearLayout.LayoutParams(-1, dp(22)))
        var startX = 0f
        var startY = 0f
        header.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startX = e.rawX; startY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - startX) / boardScale
                    val dy = (e.rawY - startY) / boardScale
                    moveNetWithCard(id, dx, dy)
                    startX = e.rawX; startY = e.rawY
                    connectorLayer.invalidate()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { saveBoard(); true }
                else -> true
            }
        }
        var resizeX = 0f
        var resizeY = 0f
        resize.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { resizeX = e.rawX; resizeY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val lp = shell.layoutParams
                    lp.width = max(dp(240), lp.width + ((e.rawX - resizeX) / boardScale).toInt())
                    lp.height = max(dp(180), lp.height + ((e.rawY - resizeY) / boardScale).toInt())
                    shell.layoutParams = lp
                    resizeX = e.rawX; resizeY = e.rawY
                    cards[id]?.put("w", lp.width / resources.displayMetrics.density)
                        ?.put("h", lp.height / resources.displayMetrics.density)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { saveBoard(); true }
                else -> true
            }
        }
        shell.layoutParams = FrameLayout.LayoutParams(dp(width), dp(height))
        shell.tag = id
        return Pair(shell, body)
    }

    private fun handleSpawnerDrag(target: View, event: android.view.DragEvent): Boolean {
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED ->
                return event.clipDescription?.hasMimeType("text/plain") == true
            android.view.DragEvent.ACTION_DROP -> {
                val kind = event.localState as? String
                    ?: event.clipData?.getItemAt(0)?.text?.toString().orEmpty()
                if (kind !in setOf("web", "note", "image", "docker")) return false
                val location = IntArray(2)
                var dockerTarget: String? = null
                var ancestor: View? = target
                while (ancestor != null && ancestor !== board) {
                    val candidateId = ancestor.tag as? String
                    if (candidateId != null && cards[candidateId]?.optString("type") == "docker") {
                        dockerTarget = candidateId
                        break
                    }
                    ancestor = ancestor.parent as? View
                }
                if (target === board) {
                    viewport.getLocationOnScreen(location)
                    val rawX = location[0] + boardX + event.x * boardScale
                    val rawY = location[1] + boardY + event.y * boardScale
                    placeNewCard(kind, rawX, rawY)
                } else {
                    target.getLocationOnScreen(location)
                    val rawX = location[0] + event.x
                    val rawY = location[1] + event.y
                    if (kind == "web" && dockerTarget != null) {
                        viewport.getLocationOnScreen(location)
                        val cardX = (rawX - location[0] - boardX) / boardScale - dp(180)
                        val cardY = (rawY - location[1] - boardY) / boardScale - dp(30)
                        promptWebsite(cardX, cardY, dockerTarget)
                    } else {
                        placeNewCard(kind, rawX, rawY)
                    }
                }
                return true
            }
            android.view.DragEvent.ACTION_DRAG_ENDED -> {
                activeSpawnerPopup?.dismiss()
                activeSpawnerPopup = null
                return true
            }
            else -> return true
        }
    }

    private fun installCardDropTargets(view: View) {
        view.setOnDragListener { target, event -> handleSpawnerDrag(target, event) }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                installCardDropTargets(view.getChildAt(index))
            }
        }
    }

    private fun showConnectPicker(sourceId: String) {
        val candidates = cards.values.filter { it.optString("id") != sourceId }
        if (candidates.isEmpty()) { Toast.makeText(this, "Add another item before connecting", Toast.LENGTH_SHORT).show(); return }
        val labels = candidates.map { item ->
            val kind = item.optString("type")
            val label = when (kind) {
                "web" -> android.net.Uri.parse(item.optString("url")).host ?: item.optString("url")
                "docker" -> item.optString("name", "Docker")
                "image" -> "Image"
                else -> item.optString("text").lineSequence().firstOrNull()?.take(32)?.ifBlank { "Note" } ?: "Note"
            }
            (when (kind) { "web" -> "🌐 "; "docker" -> "▣ "; "image" -> "▧ "; else -> "✎ " }) + label
        }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Connect to…")
            .setItems(labels) { _, which -> connectItems(sourceId, candidates[which].optString("id")) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun connectItems(firstId: String, secondId: String, confirmedProfileSwitch: Boolean = false) {
        val first = cards[firstId] ?: return
        val second = cards[secondId] ?: return
        val dockerIds = (dockerIdsForCard(firstId) + dockerIdsForCard(secondId)).toSet()
        if (dockerIds.size > 1) {
            Toast.makeText(this, "A website card cannot belong to two Dockers. Disconnect it from the old Docker first.", Toast.LENGTH_LONG).show()
            return
        }
        val targetDockerId = dockerIds.firstOrNull()
        if (targetDockerId != null && !confirmedProfileSwitch) {
            val related = linkedSetOf(firstId, secondId)
            listOf(first, second).forEach { item ->
                val existingNet = nets[item.optString("netId")]?.optJSONArray("members")
                if (existingNet != null) for (i in 0 until existingNet.length()) related.add(existingNet.optString(i))
            }
            val pagesToReload = related.count { member ->
                cards[member]?.optString("type") == "web" &&
                    cards[member]?.optString("dockerId").orEmpty() != targetDockerId
            }
            if (pagesToReload > 0) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Move website cards into Docker?")
                    .setMessage("$pagesToReload website card(s) will reload in the Docker's isolated profile. Cookies and sign-ins are not copied from the old profile, and unsaved page state may be lost.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Move") { _, _ -> connectItems(firstId, secondId, true) }
                    .show()
                return
            }
        }
        var netId = first.optString("netId").takeIf { it.isNotBlank() }
        val otherNetId = second.optString("netId").takeIf { it.isNotBlank() }
        if (netId != null && netId == otherNetId) return
        if (netId == null && otherNetId == null) {
            netId = UUID.randomUUID().toString()
            nets[netId] = JSONObject().put("id", netId).put("name", "Void net").put("members", JSONArray())
        } else if (netId == null) netId = otherNetId
        val targetId = netId ?: return
        val net = nets[targetId] ?: JSONObject().put("id", targetId).put("name", "Void net").put("members", JSONArray()).also { nets[targetId] = it }
        val members = net.optJSONArray("members") ?: JSONArray().also { net.put("members", it) }
        val all = linkedSetOf<String>()
        for (i in 0 until members.length()) all.add(members.optString(i))
        all.add(firstId); all.add(secondId)
        if (otherNetId != null && otherNetId != targetId) {
            val other = nets.remove(otherNetId)
            val otherMembers = other?.optJSONArray("members")
            if (otherMembers != null) for (i in 0 until otherMembers.length()) all.add(otherMembers.optString(i))
        }
        val merged = JSONArray()
        all.forEach { member -> merged.put(member); cards[member]?.put("netId", targetId) }
        net.put("members", merged)
        if (targetDockerId != null) {
            all.filter { cards[it]?.optString("type") == "web" }.forEach { member ->
                val oldDockerId = cards[member]?.optString("dockerId")?.takeIf { it.isNotBlank() }
                if (oldDockerId != targetDockerId) rebuildWebsiteForDocker(member, targetDockerId)
            }
            updateDockerSummary(targetDockerId)
        }
        connectorLayer.invalidate()
        saveBoard()
        Toast.makeText(this, if (targetDockerId != null) "Connected to Docker" else "Connected into ${net.optString("name")}", Toast.LENGTH_SHORT).show()
    }

    private fun updateDockerSummary(dockerId: String) {
        val count = cards.values.count { it.optString("dockerId") == dockerId }
        cardViews[dockerId]?.findViewWithTag<TextView>("docker_summary_$dockerId")?.text =
            "ISOLATED WEBSITE SPACE\n$count website card(s) connected"
    }

    private fun dockerIdsForCard(cardId: String): Set<String> {
        val result = linkedSetOf<String>()
        val direct = cards[cardId] ?: return result
        if (direct.optString("type") == "docker") result.add(cardId)
        direct.optString("dockerId").takeIf { it.isNotBlank() }?.let { result.add(it) }
        val netId = direct.optString("netId")
        val members = nets[netId]?.optJSONArray("members") ?: return result
        for (i in 0 until members.length()) {
            val memberId = members.optString(i)
            val member = cards[memberId] ?: continue
            if (member.optString("type") == "docker") result.add(memberId)
            member.optString("dockerId").takeIf { it.isNotBlank() }?.let { result.add(it) }
        }
        return result
    }

    private fun rebuildWebsiteForDocker(id: String, dockerId: String?) {
        val item = cards[id] ?: return
        val web = cardWebViews[id]
        val url = web?.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: item.optString("url")
        val shell = cardViews[id]
        val x = shell?.x ?: item.optDouble("x", 2260.0).toFloat()
        val y = shell?.y ?: item.optDouble("y", 2260.0).toFloat()
        val w = shell?.width?.takeIf { it > 0 }?.let { (it / resources.displayMetrics.density).toInt() }
            ?: item.optInt("w", 420)
        val h = shell?.height?.takeIf { it > 0 }?.let { (it / resources.displayMetrics.density).toInt() }
            ?: item.optInt("h", 540)
        val netId = item.optString("netId").takeIf { it.isNotBlank() }
        val rigid = item.optBoolean("rigid", true)
        web?.let {
            try { it.stopLoading() } catch (_: Exception) { }
            destroyPopupsForCard(id)
            webViews.remove(it)
            cardWebViews.remove(id)
            try { it.destroy() } catch (_: Exception) { }
        }
        (shell?.parent as? ViewGroup)?.removeView(shell)
        cardViews.remove(id)
        cards.remove(id)
        addWebsite(url, id, x, y, w, h, dockerId)
        cards[id]?.apply {
            if (netId != null) put("netId", netId)
            put("rigid", rigid)
        }
    }

    private fun disconnectWebsiteFromDocker(id: String) {
        val dockerId = cards[id]?.optString("dockerId").orEmpty()
        android.app.AlertDialog.Builder(this)
            .setTitle("Disconnect from Docker?")
            .setMessage("This reloads the website in the default browser profile. Its Docker sign-in stays in the Docker and is not copied.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                removeFromNet(id)
                rebuildWebsiteForDocker(id, null)
                if (dockerId.isNotBlank()) updateDockerSummary(dockerId)
                connectorLayer.invalidate()
                saveBoard()
                Toast.makeText(this, "Website moved to the default browser profile.", Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun renameDocker(id: String) {
        val field = EditText(this).apply {
            setText(cards[id]?.optString("name", "Docker") ?: "Docker")
            setTextColor(fg)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setSingleLine(true)
        }
        android.app.AlertDialog.Builder(this).setTitle("Rename Docker").setView(field)
            .setPositiveButton("Save") { _, _ ->
                val name = field.text.toString().trim().take(32)
                if (name.isNotEmpty()) {
                    cards[id]?.put("name", name)
                    (cardViews[id] as? LinearLayout)?.let { shell ->
                        ((shell.getChildAt(0) as? LinearLayout)?.getChildAt(0) as? TextView)?.text = "▣  $name"
                    }
                    saveBoard()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun moveNetWithCard(id: String, dx: Float, dy: Float) {
        val netId = cards[id]?.optString("netId").orEmpty()
        val netMembers = nets[netId]?.optJSONArray("members")
        // A non-rigid member is detached from group movement, but remains
        // connected visually and can be made rigid again at any time.
        val ids = if (netMembers == null || !(cards[id]?.optBoolean("rigid", true) ?: true)) {
            listOf(id)
        } else {
            (0 until netMembers.length()).map { netMembers.optString(it) }
                .filter { cards[it]?.optBoolean("rigid", true) ?: true }
        }
        ids.forEach { member ->
            val view = cardViews[member] ?: return@forEach
            view.x += dx; view.y += dy
            cards[member]?.put("x", view.x)?.put("y", view.y)
        }
        connectorLayer.invalidate()
    }

    private fun removeFromNet(id: String) {
        val netId = cards[id]?.optString("netId").orEmpty()
        if (netId.isBlank()) return
        val net = nets[netId] ?: return
        val old = net.optJSONArray("members") ?: JSONArray()
        val remaining = JSONArray()
        for (i in 0 until old.length()) if (old.optString(i) != id) remaining.put(old.optString(i))
        cards[id]?.remove("netId")
        if (remaining.length() < 2) {
            nets.remove(netId)
            for (i in 0 until remaining.length()) cards[remaining.optString(i)]?.remove("netId")
        } else net.put("members", remaining)
        connectorLayer.invalidate()
    }

    private fun renameNet(netId: String) {
        val net = nets[netId] ?: return
        val field = EditText(this).apply {
            setText(net.optString("name", "Void net"))
            setTextColor(fg)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        android.app.AlertDialog.Builder(this).setTitle("Rename Void net").setView(field)
            .setPositiveButton("Save") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isNotEmpty()) { net.put("name", name); saveBoard() }
            }.setNegativeButton("Cancel", null).show()
    }

    /**
     * Move the durable Void board out of the general settings file. Keep the
     * legacy values as a recovery copy; the dedicated store becomes authoritative
     * once the new keys have been populated.
     */
    private fun migrateLegacyBoardPreferences() {
        val legacy = prefs
        val editor = boardPrefs.edit()
        var changed = false
        for (key in listOf("void_board", "void_nets")) {
            if (boardPrefs.contains(key) || !legacy.contains(key)) continue
            val value = legacy.getString(key, null) ?: continue
            editor.putString(key, value)
            changed = true
        }
        if (changed) editor.apply()
    }

    private fun restoreBoard() {
        val saved = try { JSONArray(boardPrefs.getString("void_board", "[]")) } catch (_: Exception) { JSONArray() }
        val savedNets = try { JSONArray(boardPrefs.getString("void_nets", "[]")) } catch (_: Exception) { JSONArray() }
        if (boardPrefs.contains("void_camera_scale")) {
            boardScale = boardPrefs.getFloat("void_camera_scale", 1f).coerceIn(.35f, 3f)
            boardX = boardPrefs.getFloat("void_camera_x", boardX)
            boardY = boardPrefs.getFloat("void_camera_y", boardY)
            centered = true
            applyBoardTransform()
        }
        for (i in 0 until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            val id = item.optString("id", UUID.randomUUID().toString())
            val x = item.optDouble("x", 2260.0).toFloat()
            val y = item.optDouble("y", 2260.0).toFloat()
            val w = item.optInt("w", 420).coerceAtLeast(240)
            val h = item.optInt("h", 540).coerceAtLeast(180)
            when (item.optString("type")) {
                "web" -> {
                    val url = item.optString("url")
                    if (url.startsWith("https://") || url.startsWith("http://")) {
                        addWebsite(url, id, x, y, w, h, item.optString("dockerId").takeIf { it.isNotBlank() })
                    }
                }
                "docker" -> addDocker(id, x, y, item.optString("name", "Docker"), w, h)
                "note" -> {
                    val images = item.optJSONArray("images")?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
                    addNote(id, x, y, w, h, item.optString("text"), images)
                }
                "image" -> addImageCard(item.optString("uri"), id, x, y, w, h)
            }
        }
        for (i in 0 until savedNets.length()) {
            val net = savedNets.optJSONObject(i) ?: continue
            val members = net.optJSONArray("members") ?: JSONArray()
            val valid = JSONArray()
            for (j in 0 until members.length()) if (cards.containsKey(members.optString(j))) valid.put(members.optString(j))
            if (valid.length() > 1) {
                net.put("members", valid)
                nets[net.optString("id")] = net
                for (j in 0 until valid.length()) cards[valid.optString(j)]?.put("netId", net.optString("id"))
            }
        }
        connectorLayer.invalidate()
        saveBoard()
    }

    /**
     * Coalesce rapid edits (especially note typing) into one preferences write.
     * Lifecycle boundaries call persistBoardNow() to guarantee the latest state
     * is committed before Void leaves the foreground.
     */
    private fun saveBoard() {
        boardSaveHandler.removeCallbacks(persistBoardRunnable)
        boardSaveHandler.postDelayed(persistBoardRunnable, 300L)
    }

    private fun persistBoardNow() {
        val array = JSONArray()
        cards.values.forEach { item ->
            // A website card's URL changes independently of its card metadata.
            // Snapshot the live WebView URL so reopening Void restores the last page.
            val copy = JSONObject(item.toString())
            if (copy.optString("type") == "web") {
                cardWebViews[copy.optString("id")]?.url
                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?.let { copy.put("url", it) }
            }
            array.put(copy)
        }
        val netArray = JSONArray()
        nets.values.forEach { net -> netArray.put(JSONObject(net.toString())) }
        boardPrefs.edit()
            .putString("void_board", array.toString())
            .putString("void_nets", netArray.toString())
            .putFloat("void_camera_scale", boardScale)
            .putFloat("void_camera_x", boardX)
            .putFloat("void_camera_y", boardY)
            .apply()
    }

    override fun onPause() {
        boardSaveHandler.removeCallbacks(persistBoardRunnable)
        persistBoardNow()
        CookieManager.getInstance().flush()
        webViews.forEach {
            it.onPause()
            try { WebViewCompat.getProfile(it).cookieManager.flush() } catch (_: Exception) { }
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webViews.forEach { it.onResume() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // Let WebView discard regenerable in-memory resources under pressure.
            webViews.forEach { web -> try { web.clearCache(false) } catch (_: Exception) { } }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            saveBoard()
        }
    }

    override fun onDestroy() {
        boardSaveHandler.removeCallbacks(persistBoardRunnable)
        persistBoardNow()
        pendingWorkspaceImport?.let { VoidWorkspaceArchive.discard(it) }
        pendingWorkspaceImport = null
        webViews.forEach { it.stopLoading(); it.destroy() }
        webViews.clear()
        cardWebViews.clear()
        popupWebViewsByCard.clear()
        super.onDestroy()
    }

    private fun handleExternalUri(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        return when (classifyVoidNavigation(raw)) {
            VoidNavigationKind.WEB, VoidNavigationKind.ABOUT_BLANK -> false
            VoidNavigationKind.EXTERNAL -> {
                val uri = android.net.Uri.parse(raw)
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    Toast.makeText(this, "This link needs an app that isn't available", Toast.LENGTH_SHORT).show()
                }
                true
            }
            VoidNavigationKind.BLOCKED -> {
                Toast.makeText(this, "This link type is not allowed to open external apps.", Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    private fun routePopupNavigation(
        raw: String?,
        parentWeb: WebView,
        popup: WebView,
        cardId: String
    ): Boolean {
        if (raw.isNullOrBlank()) return false
        when (classifyVoidNavigation(raw)) {
            VoidNavigationKind.ABOUT_BLANK -> return false
            VoidNavigationKind.WEB -> parentWeb.post {
                if (!isFinishing && !isDestroyed && cardWebViews[cardId] === parentWeb) parentWeb.loadUrl(raw)
            }
            VoidNavigationKind.EXTERNAL, VoidNavigationKind.BLOCKED -> handleExternalUri(raw)
        }
        destroyPopupWebView(cardId, popup)
        return true
    }

    private fun destroyPopupWebView(cardId: String, popup: WebView) {
        popupWebViewsByCard[cardId]?.let { popups ->
            popups.remove(popup)
            if (popups.isEmpty()) popupWebViewsByCard.remove(cardId)
        }
        webViews.remove(popup)
        try {
            popup.stopLoading()
            (popup.parent as? ViewGroup)?.removeView(popup)
            popup.destroy()
        } catch (_: Exception) { }
    }

    private fun destroyPopupsForCard(cardId: String) {
        popupWebViewsByCard.remove(cardId)?.toList()?.forEach { popup ->
            webViews.remove(popup)
            try {
                popup.stopLoading()
                (popup.parent as? ViewGroup)?.removeView(popup)
                popup.destroy()
            } catch (_: Exception) { }
        }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.rgb(54, 39, 49))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

internal enum class VoidNavigationKind {
    WEB,
    ABOUT_BLANK,
    EXTERNAL,
    BLOCKED
}

internal fun classifyVoidNavigation(rawUrl: String): VoidNavigationKind {
    val raw = rawUrl.trim()
    if (raw.equals("about:blank", ignoreCase = true)) return VoidNavigationKind.ABOUT_BLANK
    val uri = try { URI(raw) } catch (_: Exception) { return VoidNavigationKind.BLOCKED }
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return VoidNavigationKind.BLOCKED
    return when (scheme) {
        "http", "https" -> if (!uri.host.isNullOrBlank() && uri.rawUserInfo == null) {
            VoidNavigationKind.WEB
        } else {
            VoidNavigationKind.BLOCKED
        }
        "mailto", "tel", "sms", "geo" -> VoidNavigationKind.EXTERNAL
        else -> VoidNavigationKind.BLOCKED
    }
}
