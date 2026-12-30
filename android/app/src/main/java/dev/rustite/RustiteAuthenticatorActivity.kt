package dev.rustite

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.BitmapFactory
import android.net.Uri
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Local-only authenticator UI. TOTP seeds stay inside the encrypted Android Keystore vault.
 * This screen does not enable or claim Rustite account MFA.
 */
class RustiteAuthenticatorActivity : ComponentActivity() {
    private val vault by lazy {
        RustiteAuthenticatorVault(getSharedPreferences("rustite_authenticator_vault", MODE_PRIVATE))
    }
    private val handler = Handler(Looper.getMainLooper())
    private val imageDecoder = Executors.newSingleThreadExecutor()
    private val galleryPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) decodeGalleryQr(uri)
    }
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val rows = mutableListOf<Row>()
    private var foreground = false
    private var copiedCode: String? = null
    private var copiedClipLabel: String? = null

    private data class Row(
        val entry: RustiteAuthenticatorVault.Entry,
        val code: TextView,
        val timer: TextView
    )

    private val tick = object : Runnable {
        override fun run() {
            if (!foreground || isFinishing || isDestroyed) return
            updateCodes()
            handler.postDelayed(this, 1000L)
        }
    }

    private val clearClipboard = Runnable {
        val expectedCode = copiedCode
        val expectedLabel = copiedClipLabel
        if (expectedCode != null && expectedLabel != null) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
            val currentLabel = clip?.description?.label?.toString()
            val currentText = clip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (currentLabel == expectedLabel && currentText == expectedCode) {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
        copiedCode = null
        copiedClipLabel = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        window.statusBarColor = Color.rgb(10, 10, 14)
        window.navigationBarColor = Color.rgb(10, 10, 14)
        buildScreen()
        intent.getStringExtra(EXTRA_PROVISIONING_URI)?.let { provisioningUri ->
            intent.removeExtra(EXTRA_PROVISIONING_URI)
            window.decorView.post { handleProvisioningUri(provisioningUri) }
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        renderVault()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        foreground = false
        handler.removeCallbacks(tick)
        rows.forEach { it.code.text = "••••••" }
        rows.forEach { it.timer.text = "Hidden while app is in the background" }
        handler.removeCallbacks(clearClipboard)
        clearClipboard.run()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        clearClipboard.run()
        imageDecoder.shutdownNow()
        super.onDestroy()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(10, 10, 14))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(28))
        }
        scroll.addView(root)
        setContentView(scroll)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(actionButton("‹", false) { finish() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        val title = TextView(this).apply {
            text = "RUSTITE  /  AUTHENTICATOR"
            textSize = 15f
            letterSpacing = 0.06f
            setTextColor(RED)
            setPadding(dp(12), 0, 0, 0)
        }
        header.addView(title, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(header)

        root.addView(label("YOUR CODES", 11f, RED).apply {
            setPadding(dp(2), dp(24), 0, dp(6))
        })
        root.addView(label("One-time codes, stored on this device.", 23f, WHITE))
        root.addView(label(
            "Your authenticator secrets are encrypted locally with Android Keystore. They are not uploaded to Rustite cloud sync.",
            13f, MUTED
        ).apply { setPadding(0, dp(8), 0, dp(16)) })

        root.addView(actionButton("+  Add account manually", true) { showAddDialog() },
            LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(8) })
        val qrActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        qrActions.addView(actionButton("Scan QR with camera", false) { scanQrWithCamera() },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(7) })
        qrActions.addView(actionButton("Choose QR image", false) { galleryPicker.launch("image/*") },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(7) })
        root.addView(qrActions, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        status = label("Loading your encrypted vault…", 12f, MUTED)
        root.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val note = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = panelBackground()
        }
        note.addView(label("SECURITY NOTES", 11f, RED))
        note.addView(label(
            "• Codes refresh automatically every 30 seconds.\n" +
            "• This vault is local to this installation and is not part of account sync.\n" +
            "• Screenshots and non-secure displays are blocked on this screen.\n" +
            "• Rustite account two-factor authentication is a separate feature and is not enabled here.",
            12f, MUTED
        ).apply { setPadding(0, dp(8), 0, 0) })
        root.addView(note, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
    }

    private fun renderVault() {
        list.removeAllViews()
        rows.clear()
        val entries = try {
            vault.list()
        } catch (error: Exception) {
            status.text = "Vault unavailable. Your encrypted data has been preserved."
            list.addView(label(
                "Rustite could not unlock the authenticator vault. Do not clear app data or reinstall. " +
                    "The vault will not be reset automatically.\n\nDetails: ${error.message ?: "secure storage error"}",
                13f, RED
            ))
            return
        }

        if (entries.isEmpty()) {
            status.text = "No accounts yet"
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(28), dp(18), dp(28))
                background = panelBackground()
            }
            empty.addView(label("Your vault is empty", 18f, WHITE))
            empty.addView(label(
                "Scan an authenticator QR code with your camera, choose a saved QR image, or enter a setup key manually.",
                13f, MUTED
            ).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
            list.addView(empty)
            return
        }

        status.text = "${entries.size} account(s) · encrypted local storage"
        entries.forEach { entry ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(15), dp(14), dp(15), dp(14))
                background = panelBackground()
            }
            card.addView(label(entry.issuer, 17f, WHITE))
            card.addView(label(entry.account, 12f, MUTED).apply {
                setPadding(0, dp(3), 0, dp(10))
            })
            val code = label("••••••", 34f, RED).apply {
                letterSpacing = 0.12f
                setPadding(0, dp(3), 0, dp(1))
                contentDescription = "One-time code"
            }
            val timer = label("Waiting for clock…", 11f, MUTED)
            card.addView(code)
            card.addView(timer)
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.addView(actionButton("Copy code", false) { copyCode(entry.id) },
                LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) })
            actions.addView(actionButton("Remove", false) { confirmRemove(entry) },
                LinearLayout.LayoutParams(0, dp(42), 1f))
            card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(11) })
            rows.add(Row(entry, code, timer))
        }
        updateCodes()
    }

    private fun updateCodes() {
        if (!foreground) return
        val codes = try { vault.codes() } catch (_: Exception) { emptyMap() }
        rows.forEach { row ->
            val result = codes[row.entry.id]
            if (result == null) {
                row.code.text = "••••••"
                row.timer.text = "Code temporarily unavailable"
            } else {
                row.code.text = result.value
                row.timer.text = "Refreshes in ${result.secondsRemaining}s"
            }
        }
    }

    private fun scanQrWithCamera() {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue
                if (raw.isNullOrBlank()) {
                    Toast.makeText(this, "No readable QR data was found.", Toast.LENGTH_LONG).show()
                } else {
                    handleProvisioningUri(raw)
                }
            }
            .addOnCanceledListener {
                // Cancellation is an ordinary user action.
            }
            .addOnFailureListener {
                Toast.makeText(
                    this,
                    "Camera scanner is unavailable. Check Google Play services or choose a QR image instead.",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun decodeGalleryQr(uri: Uri) {
        status.text = "Reading QR image locally…"
        imageDecoder.execute {
            val result = try {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 20 * 1024 * 1024) { "Image is too large to scan safely" }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: throw IllegalArgumentException("Could not open that image")

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Selected file is not a readable image" }
                val sample = maxOf(1, Integer.highestOneBit(maxOf(bounds.outWidth, bounds.outHeight) / 2048))
                val bitmap = BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                ) ?: throw IllegalArgumentException("Could not decode that image")
                try {
                    val width = bitmap.width
                    val height = bitmap.height
                    val pixels = IntArray(width * height)
                    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                    val source = RGBLuminanceSource(width, height, pixels)
                    val hints = mapOf(
                        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true,
                        DecodeHintType.CHARACTER_SET to "UTF-8"
                    )
                    val reader = MultiFormatReader().apply { setHints(hints) }
                    try {
                        reader.decode(BinaryBitmap(HybridBinarizer(source))).text
                    } catch (_: Exception) {
                        reader.reset()
                        reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source))).text
                    }
                } finally {
                    bitmap.recycle()
                }
            } catch (error: Exception) {
                "ERROR:${error.message?.take(120) ?: "No QR code could be read"}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result.startsWith("ERROR:")) {
                    status.text = "No QR code imported"
                    Toast.makeText(this, result.removePrefix("ERROR:"), Toast.LENGTH_LONG).show()
                } else {
                    status.text = "QR image scanned locally"
                    handleProvisioningUri(result)
                }
            }
        }
    }

    private fun handleProvisioningUri(raw: String) {
        val provisioning = try {
            OtpAuthUriParser.parse(raw)
        } catch (error: Exception) {
            Toast.makeText(
                this,
                error.message ?: "Unsupported authenticator QR code.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // The QR payload is intentionally never logged, displayed, or sent to cloud services.
        android.app.AlertDialog.Builder(this)
            .setTitle("Add authenticator account?")
            .setMessage(
                "Service: ${provisioning.issuer}\n" +
                    "Account: ${provisioning.account}\n" +
                    "Code format: ${provisioning.digits} digits\n" +
                    "Refresh period: ${provisioning.periodSeconds} seconds\n" +
                    "Algorithm: ${provisioning.algorithm}\n\n" +
                    "The secret will be saved only in your encrypted local vault."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save securely") { _, _ ->
                try {
                    vault.add(
                        provisioning.issuer,
                        provisioning.account,
                        provisioning.secretBase32,
                        provisioning.digits,
                        provisioning.periodSeconds,
                        provisioning.algorithm
                    )
                    renderVault()
                    Toast.makeText(this, "Authenticator account added securely.", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) {
                    Toast.makeText(
                        this,
                        error.message?.take(150) ?: "Could not save this authenticator account.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .show()
    }

    private fun showAddDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(hintText: String, secret: Boolean = false): EditText {
            return EditText(this).apply {
                hint = hintText
                textSize = 15f
                setSingleLine(true)
                setTextColor(WHITE)
                setHintTextColor(MUTED)
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                if (secret) transformationMethod = PasswordTransformationMethod.getInstance()
                if (Build.VERSION.SDK_INT >= 26) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                background = rounded(Color.rgb(29, 29, 36), 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
        }
        val issuer = field("Service name (for example, Example)")
        val account = field("Account label (for example, you@example.com)")
        val secret = field("Setup key / Base32 secret", secret = true)
        form.addView(issuer, fieldParams())
        form.addView(account, fieldParams())
        form.addView(secret, fieldParams())
        form.addView(label(
            "Enter the setup key provided by the service. Spaces and hyphens are ignored. " +
                "Manual entry uses the standard six-digit, 30-second SHA-1 profile.",
            12f, MUTED
        ).apply { setPadding(0, dp(6), 0, 0) })

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Add authenticator account")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save securely", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    vault.add(
                        issuer.text.toString(),
                        account.text.toString(),
                        secret.text.toString()
                    )
                    secret.text?.clear()
                    dialog.dismiss()
                    renderVault()
                    Toast.makeText(this, "Authenticator account added.", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) {
                    Toast.makeText(
                        this,
                        error.message?.take(150) ?: "Could not add this account.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        dialog.show()
    }

    private fun confirmRemove(entry: RustiteAuthenticatorVault.Entry) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Remove authenticator?")
            .setMessage("Remove the locally stored code for ${entry.issuer} · ${entry.account}? This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                try {
                    vault.remove(entry.id)
                    renderVault()
                    Toast.makeText(this, "Authenticator account removed.", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) {
                    Toast.makeText(this, "Could not update the encrypted vault.", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun copyCode(id: String) {
        val code = try { vault.code(id).value } catch (_: Exception) {
            Toast.makeText(this, "Code unavailable.", Toast.LENGTH_SHORT).show()
            return
        }
        val clipLabel = "Rustite one-time code:${UUID.randomUUID()}"
        val clip = ClipData.newPlainText(clipLabel, code)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(
                if (Build.VERSION.SDK_INT >= 33) android.content.ClipDescription.EXTRA_IS_SENSITIVE
                else "android.content.extra.IS_SENSITIVE",
                true
            )
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(clip)
        copiedCode = code
        copiedClipLabel = clipLabel
        handler.removeCallbacks(clearClipboard)
        handler.postDelayed(clearClipboard, 30_000L)
        Toast.makeText(this, "Code copied. Clipboard copy clears after 30 seconds.", Toast.LENGTH_SHORT).show()
    }

    private fun fieldParams() = LinearLayout.LayoutParams(-1, dp(48)).apply {
        bottomMargin = dp(10)
    }

    private fun actionButton(textValue: String, primary: Boolean, action: () -> Unit): Button =
        Button(this).apply {
            text = textValue
            textSize = 13f
            isAllCaps = false
            setTextColor(WHITE)
            background = rounded(if (primary) RED_DARK else Color.rgb(32, 25, 30), 12)
            stateListAnimator = null
            setOnClickListener { action() }
        }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun panelBackground() = GradientDrawable().apply {
        setColor(Color.rgb(20, 20, 26))
        cornerRadius = dp(15).toFloat()
        setStroke(dp(1), Color.rgb(91, 38, 49))
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_PROVISIONING_URI = "dev.rustite.extra.AUTHENTICATOR_PROVISIONING_URI"
        private val RED = Color.rgb(239, 65, 81)
        private val RED_DARK = Color.rgb(126, 30, 46)
        private val WHITE = Color.rgb(245, 242, 244)
        private val MUTED = Color.rgb(174, 160, 166)
    }
}
