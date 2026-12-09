package dev.rustite

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** Infinite-feeling spatial workspace. Website WebViews remain live and interactive on the board. */
class VoidActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("rustite_settings", MODE_PRIVATE) }
    private lateinit var viewport: FrameLayout
    private lateinit var board: FrameLayout
    private var boardScale = 1f
    private var boardX = 0f
    private var boardY = 0f
    private var centered = false
    private val cards = mutableMapOf<String, JSONObject>()
    private val webViews = mutableListOf<WebView>()
    private val bg = Color.rgb(5, 6, 10)
    private val panel = Color.rgb(19, 22, 30)
    private val accent = Color.rgb(225, 31, 52)
    private val fg = Color.rgb(240, 243, 248)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        buildUi()
        restoreBoard()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(10, 11, 16))
        }
        top.addView(TextView(this).apply {
            text = "◈  RUSTITE VOID"
            textSize = 15f
            letterSpacing = .12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        top.addView(toolButton("＋ Website") { promptWebsite() })
        top.addView(toolButton("＋ Note") { addNote() })
        top.addView(toolButton("−") { zoomBy(.85f) })
        top.addView(toolButton("+") { zoomBy(1.18f) })
        top.addView(toolButton("Browser") { finish() })
        root.addView(top, LinearLayout.LayoutParams(-1, dp(60)))
        viewport = FrameLayout(this).apply { setBackgroundColor(bg) }
        board = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(7, 8, 13))
            background = GradientDrawable().apply {
                setColor(Color.rgb(7, 8, 13))
                setStroke(dp(1), Color.rgb(18, 21, 29))
            }
        }
        viewport.addView(board, FrameLayout.LayoutParams(dp(5000), dp(5000)))
        viewport.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!centered) {
                boardX = viewport.width / 2f - dp(2500)
                boardY = viewport.height / 2f - dp(2500)
                centered = true
                applyBoardTransform()
            }
        }
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val focusScreenX = boardX + detector.focusX * boardScale
                val focusScreenY = boardY + detector.focusY * boardScale
                val old = boardScale
                boardScale = (boardScale * detector.scaleFactor).coerceIn(.45f, 2.2f)
                val ratio = boardScale / old
                boardX = focusScreenX - (focusScreenX - boardX) * ratio
                boardY = focusScreenY - (focusScreenY - boardY) * ratio
                applyBoardTransform()
                return true
            }
        })
        var lastX = 0f
        var lastY = 0f
        board.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = event.rawX; lastY = event.rawY }
                MotionEvent.ACTION_MOVE -> if (!scaleDetector.isInProgress && event.pointerCount == 1) {
                    boardX += event.rawX - lastX
                    boardY += event.rawY - lastY
                    applyBoardTransform()
                    lastX = event.rawX; lastY = event.rawY
                }
            }
            true
        }
        root.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun applyBoardTransform() {
        board.translationX = boardX
        board.translationY = boardY
        board.scaleX = boardScale
        board.scaleY = boardScale
    }

    private fun zoomBy(factor: Float) {
        val old = boardScale
        boardScale = (boardScale * factor).coerceIn(.45f, 2.2f)
        val cx = viewport.width / 2f
        val cy = viewport.height / 2f
        val ratio = boardScale / old
        boardX = cx - (cx - boardX) * ratio
        boardY = cy - (cy - boardY) * ratio
        applyBoardTransform()
    }

    private fun toolButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 10f
        isAllCaps = false
        setTextColor(fg)
        background = rounded(panel, 12)
        minWidth = dp(42)
        setPadding(dp(7), 0, dp(7), 0)
        setOnClickListener { action() }
    }

    private fun promptWebsite() {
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
                    addWebsite(url)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun addWebsite(url: String, id: String = UUID.randomUUID().toString(), x: Float = 2260f, y: Float = 2260f, w: Int = 420, h: Int = 540) {
        val card = makeCard(id, "WEBSITE", x, y, w, h)
        val web = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            loadUrl(url)
        }
        webViews.add(web)
        card.second.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        board.addView(card.first)
        cards[id] = JSONObject().put("id", id).put("type", "web").put("url", url)
            .put("x", x).put("y", y).put("w", w).put("h", h)
        saveBoard()
    }

    private fun addNote(id: String = UUID.randomUUID().toString(), x: Float = 2760f, y: Float = 2380f,
                        w: Int = 300, h: Int = 260, content: String = "") {
        val card = makeCard(id, "NOTE", x, y, w, h)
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
        board.addView(card.first)
        cards[id] = JSONObject().put("id", id).put("type", "note").put("text", content)
            .put("x", x).put("y", y).put("w", w).put("h", h)
        saveBoard()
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
            text = if (kind == "WEB") "◉  LIVE WEBSITE" else "✎  NOTE"
            textSize = 10f
            letterSpacing = .08f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(42), 1f))
        header.addView(toolButton("×") {
            val data = cards.remove(id)
            val child = (0 until board.childCount).map { board.getChildAt(it) }.firstOrNull { it === shell }
            if (child != null) board.removeView(child)
            webViews.filter { it.parent == null }.forEach { it.destroy() }
            saveBoard()
        })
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
                    shell.x += (e.rawX - startX) / boardScale
                    shell.y += (e.rawY - startY) / boardScale
                    startX = e.rawX; startY = e.rawY
                    cards[id]?.put("x", shell.x)?.put("y", shell.y)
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

    private fun restoreBoard() {
        val saved = try { JSONArray(prefs.getString("void_board", "[]")) } catch (_: Exception) { JSONArray() }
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
                    if (url.startsWith("https://") || url.startsWith("http://")) addWebsite(url, id, x, y, w, h)
                }
                "note" -> addNote(id, x, y, w, h, item.optString("text"))
            }
        }
    }

    private fun saveBoard() {
        val array = JSONArray()
        cards.values.forEach { item -> array.put(item) }
        prefs.edit().putString("void_board", array.toString()).apply()
    }

    override fun onPause() {
        saveBoard()
        webViews.forEach { it.onPause() }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webViews.forEach { it.onResume() }
    }

    override fun onDestroy() {
        webViews.forEach { it.stopLoading(); it.destroy() }
        webViews.clear()
        super.onDestroy()
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.rgb(54, 39, 49))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
