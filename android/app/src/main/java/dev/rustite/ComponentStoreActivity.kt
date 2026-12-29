package dev.rustite

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64

/** Verified marketplace for independently published Rustite components. */
class ComponentStoreActivity : ComponentActivity() {
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var components: List<VerifiedComponent> = emptyList()
    private var busy = false
    private val marketplacePolicy by lazy { getSharedPreferences("rustite_marketplace_policy", MODE_PRIVATE) }

    private data class VerifiedComponent(
        val id: String,
        val componentType: String,
        val name: String,
        val version: String,
        val description: String,
        val license: String,
        val publisherName: String,
        val packageName: String,
        val versionCode: Long,
        val artifactUrl: String,
        val artifactSize: Long,
        val artifactSha256: String,
        val signingCertificateSha256: String
    )

    private data class InstalledComponent(val versionCode: Long, val certificateSha256: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(0xFF0D0D11.toInt())
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(0xFFE6E6EA.toInt())
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(42), dp(48)))
        header.addView(TextView(this).apply {
            text = "RUSTITE STORE"; textSize = 18f; letterSpacing = 0.12f
            setTextColor(0xFFF2F2F5.toInt()); gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(TextView(this).apply {
            text = "↻ Refresh"; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            contentDescription = "Refresh Marketplace listings"
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { loadCatalog() }
        }, LinearLayout.LayoutParams(dp(88), dp(44)))
        root.addView(header)
        root.addView(TextView(this).apply {
            text = "Verified components for your Rustite setup"
            textSize = 12f; setTextColor(0xFF9A9AA5.toInt())
            setPadding(0, 0, 0, dp(16))
        })
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        status = TextView(this).apply {
            textSize = 12f; setTextColor(0xFFB9B9C2.toInt())
            setPadding(0, dp(12), 0, dp(4))
        }
        root.addView(status)
        setContentView(root)
        if (marketplacePolicy.getBoolean(KEY_TOS_ACKNOWLEDGED, false)) loadCatalog() else showMarketplaceNotice()
    }

    override fun onResume() {
        super.onResume()
        if (::body.isInitialized && components.isNotEmpty() && !busy) renderCatalog()
    }

    /** The acknowledgement is write-once: the app only ever stores true and exposes no reset path. */
    private fun showMarketplaceNotice() {
        if (isFinishing || isDestroyed) return
        android.app.AlertDialog.Builder(this)
            .setTitle("Rustite Marketplace safety notice")
            .setMessage("Rustite Marketplace contains third-party modules that may not be fully reviewed or guaranteed safe. " +
                "Rustite moderators and automated security checks may miss malicious software. " +
                "Review module permissions and only activate modules you trust.")
            .setCancelable(false)
            .setNeutralButton("View TOS") { _, _ -> showMarketplaceTos() }
            .setNegativeButton("No Thanks") { _, _ -> finish() }
            .setPositiveButton("Acknowledge") { _, _ ->
                if (marketplacePolicy.getBoolean(KEY_TOS_ACKNOWLEDGED, false)) { loadCatalog(); return@setPositiveButton }
                val saved = marketplacePolicy.edit()
                    .putBoolean(KEY_TOS_ACKNOWLEDGED, true)
                    .putLong(KEY_TOS_ACKNOWLEDGED_AT, System.currentTimeMillis())
                    .commit()
                if (saved) { appendAcknowledgementAudit(); loadCatalog() }
                else {
                    Toast.makeText(this, "Could not save the acknowledgement. Marketplace remains locked.", Toast.LENGTH_LONG).show()
                    showMarketplaceNotice()
                }
            }
            .show()
    }

    private fun showMarketplaceTos() {
        val content = TextView(this).apply {
            text = MARKETPLACE_TOS; textSize = 14f; setTextColor(0xFFE6E6EA.toInt())
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        val scroll = ScrollView(this).apply { addView(content) }
        android.app.AlertDialog.Builder(this)
            .setTitle("Rustite Marketplace Terms of Use")
            .setView(scroll)
            .setCancelable(false)
            .setPositiveButton("Back to Marketplace") { _, _ -> showMarketplaceNotice() }
            .show()
    }

    private fun appendAcknowledgementAudit() {
        try {
            val store = getSharedPreferences("rustite_dev_console", MODE_PRIVATE)
            val logs = JSONArray(store.getString("entries", "[]") ?: "[]")
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            logs.put(JSONObject().put("time", stamp).put("level", "INFO").put("source", "Marketplace")
                .put("detail", "MARKETPLACE_TOS_ACKNOWLEDGED=true (write-once flag)"))
            val trimmed = JSONArray()
            for (i in maxOf(0, logs.length() - 250) until logs.length()) trimmed.put(logs.getJSONObject(i))
            store.edit().putString("entries", trimmed.toString()).apply()
        } catch (_: Exception) { }
    }
    private fun loadCatalog() {
        if (busy) return
        busy = true
        showMessage("Verifying the Rustite Marketplace catalog…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { fetchAndVerifyCatalog() } }
            busy = false
            result.onSuccess {
                components = it
                renderCatalog()
            }.onFailure {
                components = emptyList()
                showMessage("The marketplace catalog could not be verified. No components are available.\n\n${it.message ?: "Network or verification error"}")
            }
        }
    }

    private fun fetchAndVerifyCatalog(): List<VerifiedComponent> {
        val catalogBytes = httpsGet(CATALOG_URL, MAX_METADATA_BYTES)
        val catalog = JSONObject(String(catalogBytes, Charsets.UTF_8))
        verifySignedJson(catalog, "catalog")
        require(catalog.optInt("schemaVersion") == 1) { "Unsupported catalog version" }
        val entries = catalog.optJSONArray("components") ?: error("Catalog has no component list")
        val verified = mutableListOf<VerifiedComponent>()

        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: error("Invalid catalog entry at index $i")
            val id = entry.getString("id")
            require(id.matches(Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$"))) { "Invalid component ID" }
            val manifestUrl = entry.getString("manifestUrl")
            require(manifestUrl.startsWith("https://")) { "Manifest URL must use HTTPS" }
            val manifestBytes = httpsGet(manifestUrl, MAX_METADATA_BYTES)
            require(sha256(manifestBytes) == entry.getString("manifestSha256").lowercase()) {
                "Manifest checksum mismatch for $id"
            }
            val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
            verifySignedJson(manifest, "manifest for $id")
            require(manifest.optInt("schemaVersion") == 1) { "Unsupported manifest version for $id" }
            require(manifest.getString("id") == id) { "Manifest identity mismatch for $id" }

            val type = manifest.getString("componentType")
            require(type == "android_app" || type == "web_component") { "Unsupported component type: $type" }
            val compatibility = manifest.getJSONObject("compatibility")
            require(rustiteVersionCode() >= compatibility.getLong("minRustiteVersionCode")) {
                "$id requires a newer Rustite version"
            }
            require(Build.VERSION.SDK_INT >= compatibility.getInt("minAndroidApi")) {
                "$id requires a newer Android version"
            }
            val publisherName = manifest.getJSONObject("publisher").getString("displayName")
            val full = manifest.getJSONObject("artifacts").getJSONObject("full")
            val artifactUrl = full.getString("url")
            require(artifactUrl.startsWith("https://")) { "Artifact URL must use HTTPS" }
            val artifactSize = full.getLong("sizeBytes")
            require(artifactSize in 1..MAX_ARTIFACT_BYTES) { "Artifact size is outside the allowed limit" }
            val digest = full.getString("sha256").lowercase()
            require(digest.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid artifact checksum" }

            var packageName = ""
            var versionCode = 0L
            var certificate = ""
            if (type == "android_app") {
                val android = manifest.getJSONObject("android")
                packageName = android.getString("packageName")
                versionCode = android.getLong("versionCode")
                certificate = android.getString("signingCertificateSha256").lowercase()
                require(certificate.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid APK signing certificate" }
            }

            verified.add(
                VerifiedComponent(
                    id = id,
                    componentType = type,
                    name = manifest.getString("name"),
                    version = manifest.getString("version"),
                    description = manifest.getString("description"),
                    license = manifest.getString("license"),
                    publisherName = publisherName,
                    packageName = packageName,
                    versionCode = versionCode,
                    artifactUrl = artifactUrl,
                    artifactSize = artifactSize,
                    artifactSha256 = digest,
                    signingCertificateSha256 = certificate
                )
            )
        }
        return verified
    }

    private fun verifySignedJson(document: JSONObject, source: String) {
        val signatureObject = document.optJSONObject("signature") ?: error("Missing publisher signature in $source")
        require(signatureObject.getString("algorithm") == "Ed25519") { "Unsupported signature algorithm in $source" }
        require(signatureObject.getString("keyId") == KEY_ID) { "Untrusted signing key in $source" }
        val signatureBytes = Base64.getDecoder().decode(signatureObject.getString("value"))
        val unsigned = JSONObject(document.toString()).apply { remove("signature") }
        val canonical = canonicalJson(unsigned).toByteArray(Charsets.UTF_8)

        // Parse the pinned SubjectPublicKeyInfo and verify with BC's lightweight Ed25519 API.
        // This avoids Android JCA provider-selection differences across OS versions.
        val publicKeyInfo = SubjectPublicKeyInfo.getInstance(Base64.getDecoder().decode(PINNED_PUBLIC_KEY))
        val rawPublicKey = publicKeyInfo.publicKeyData.bytes
        require(rawPublicKey.size == 32) { "Invalid pinned Ed25519 public key" }
        val verifier = Ed25519Signer()
        verifier.init(false, Ed25519PublicKeyParameters(rawPublicKey, 0))
        verifier.update(canonical, 0, canonical.size)
        require(verifier.verifySignature(signatureBytes)) { "Publisher signature is invalid in $source" }
    }

    // Matches Python json.dumps(ensure_ascii=False, sort_keys=True, separators=(",", ":")).
    // Keep string escaping explicit instead of relying on platform-specific org.json quoting.
    private fun quoteCanonicalString(value: String): String {
        val out = StringBuilder(value.length + 2).append('"')
        for (character in value) {
            when (character) {
                '"' -> out.append('\\').append('"')
                '\\' -> out.append('\\').append('\\')
                '\b' -> out.append('\\').append('b')
                '\u000c' -> out.append('\\').append('f')
                '\n' -> out.append('\\').append('n')
                '\r' -> out.append('\\').append('r')
                '\t' -> out.append('\\').append('t')
                else -> {
                    if (character.code < 0x20) {
                        out.append('\\').append('u')
                        out.append(character.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(character)
                    }
                }
            }
        }
        return out.append('"').toString()
    }

    // Signed documents use integer numbers only.
    private fun canonicalJson(value: Any?): String = when {
        value == null || value == JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().toList().sorted()
            .joinToString(",", "{", "}") { key -> quoteCanonicalString(key) + ":" + canonicalJson(value.get(key)) }
        value is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
        value is String -> quoteCanonicalString(value)
        value is Boolean -> if (value) "true" else "false"
        value is Number -> {
            val raw = value.toString()
            require(!raw.contains('.') && !raw.contains('e', true)) { "Non-integer JSON numbers are not allowed" }
            raw.toLong().toString()
        }
        else -> error("Unsupported JSON value")
    }

    private fun renderCatalog() {
        body.removeAllViews()
        if (components.isEmpty()) {
            body.addView(infoText("The marketplace is online and its signed catalog is valid, but no components have been published yet."))
            status.text = "Catalog verified · 0 components"
            return
        }

        for (component in components) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF19191F.toInt()); cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), 0xFF6D2635.toInt())
                }
            }
            card.addView(TextView(this).apply {
                text = component.name; textSize = 21f; setTextColor(0xFFF4F4F6.toInt())
            })
            card.addView(TextView(this).apply {
                text = "${component.componentType.replace('_', ' ').uppercase()}  ·  v${component.version}"
                textSize = 10f; letterSpacing = 0.08f; setTextColor(0xFFE27A8B.toInt())
                setPadding(0, dp(5), 0, dp(10))
            })
            card.addView(TextView(this).apply {
                text = component.description; textSize = 13f; setTextColor(0xFFD0D0D7.toInt())
            })
            card.addView(TextView(this).apply {
                text = "Publisher: ${component.publisherName}  ·  License: ${component.license}  ·  Verified metadata"
                textSize = 11f; setTextColor(0xFF9B9BA6.toInt()); setPadding(0, dp(12), 0, dp(8))
            })

            if (component.componentType == "web_component") {
                card.addView(infoText("This web component is listed and verified. Its restricted hosting runtime is not enabled in this Store build."))
            } else {
                val installed = installedComponent(component.packageName)
                when {
                    installed == null -> addAction(card, "Download and install") { downloadAndInstall(component) }
                    installed.certificateSha256 != component.signingCertificateSha256 ->
                        card.addView(infoText("Installed app has a different signing identity. Update blocked to protect the existing installation."))
                    installed.versionCode >= component.versionCode ->
                        addAction(card, "Open installed app") { openInstalled(component.packageName) }
                    else -> addAction(card, "Download update") { downloadAndInstall(component) }
                }
            }
            body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        status.text = "Catalog verified · ${components.size} component(s)"
    }

    private fun downloadAndInstall(component: VerifiedComponent) {
        if (busy) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Allow APK installation")
                .setMessage("Android requires you to allow Rustite to request this installation. Rustite will still pass the verified APK to Android for your approval.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }.show()
            return
        }
        busy = true
        status.text = "Downloading and verifying component…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { downloadVerifiedApk(component) } }
            busy = false
            result.onSuccess { apk ->
                try {
                    val uri = FileProvider.getUriForFile(this@ComponentStoreActivity, "$packageName.fileprovider", apk)
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(install)
                    status.text = "Android's installer is ready. Approve the installation there."
                } catch (error: Exception) {
                    status.text = "Could not open Android's installer: ${error.message}"
                }
            }.onFailure {
                status.text = "Install preparation failed: ${it.message ?: "verification error"}"
                Toast.makeText(this@ComponentStoreActivity, "Component was not installed.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun downloadVerifiedApk(component: VerifiedComponent): File {
        val dir = File(filesDir, "updates").apply { mkdirs() }
        val safeId = component.id.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val target = File(dir, "component-$safeId-${component.versionCode}.apk")
        val temporary = File(dir, "component-$safeId-${component.versionCode}.apk.part")
        val url = URL(component.artifactUrl)
        require(url.protocol == "https") { "Only HTTPS artifact downloads are allowed" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 45000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Rustite-Marketplace/1")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "APK download HTTP ${connection.responseCode}" }
            val declared = connection.contentLengthLong
            if (declared > 0) require(declared == component.artifactSize) {
                "APK size header does not match the signed manifest"
            }
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= component.artifactSize && total <= MAX_ARTIFACT_BYTES) {
                            "APK download exceeded the signed size limit"
                        }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(total == component.artifactSize) { "Downloaded APK size does not match the signed manifest" }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(actualSha == component.artifactSha256) { "Downloaded APK checksum mismatch" }
            if (target.exists()) target.delete()
            require(temporary.renameTo(target)) { "Could not finalize the verified APK download" }
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }

        val archive = packageManager.getPackageArchiveInfo(target.absolutePath, packageInfoFlags())
            ?: error("Downloaded file is not a valid APK")
        require(archive.packageName == component.packageName) { "APK package name does not match the manifest" }
        val archiveVersion = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        require(archiveVersion == component.versionCode) { "APK version code does not match the manifest" }
        require(archiveCertificateSha256(archive) == component.signingCertificateSha256) {
            "APK signing certificate does not match the publisher manifest"
        }
        return target
    }

    private fun installedComponent(packageName: String): InstalledComponent? = try {
        val info = packageManager.getPackageInfo(packageName, packageInfoFlags())
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        InstalledComponent(version, archiveCertificateSha256(info))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun packageInfoFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun archiveCertificateSha256(info: PackageInfo): String {
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        val certificate = signatures?.firstOrNull()?.toByteArray() ?: error("APK signing certificate is missing")
        return sha256(certificate)
    }

    private fun openInstalled(packageName: String) {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) status.text = "The installed component has no launch activity."
        else startActivity(launch)
    }

    private fun httpsGet(rawUrl: String, maxBytes: Long): ByteArray {
        val url = URL(rawUrl)
        require(url.protocol == "https") { "Only HTTPS resources are allowed" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Rustite-Marketplace/1")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val declared = connection.contentLengthLong
            if (declared > 0) require(declared <= maxBytes) { "Remote file exceeds size limit" }
            return connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= maxBytes) { "Download exceeded size limit" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun rustiteVersionCode(): Long {
        val info = packageManager.getPackageInfo(packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    private fun addAction(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = TextView(this).apply {
            text = label; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt()); setPadding(dp(12), dp(12), dp(12), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF7C2638.toInt()); cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
    }

    private fun infoText(message: String) = TextView(this).apply {
        text = message; textSize = 12f; setTextColor(0xFFE6B6BF.toInt())
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun showMessage(message: String) {
        body.removeAllViews()
        body.addView(infoText(message))
        addAction(body, "Retry catalog check") { loadCatalog() }
        status.text = "Store security checks are enabled."
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val KEY_TOS_ACKNOWLEDGED = "marketplace_tos_acknowledged_v1"
        private const val KEY_TOS_ACKNOWLEDGED_AT = "marketplace_tos_acknowledged_at_v1"
        private const val MARKETPLACE_TOS = """
RUSTITE MARKETPLACE TERMS OF USE

1. Third-party software
Marketplace modules may be created and maintained by independent developers. Rustite does not control every module's development or behaviour.

2. Review is not a guarantee
Rustite moderators and automated checks make reasonable efforts to identify malicious or unsafe modules. They may miss threats. A verified signature or marketplace listing confirms provenance and integrity checks, not that software is harmless.

3. Permission review
Before activating a module, review every permission it requests and decide whether those permissions are appropriate for its stated purpose. Do not activate modules you do not trust. If an update requests additional permissions, review the new request before allowing it.

4. User choice and responsibility
You choose which third-party modules to download, install and activate. Android may show additional installation or permission prompts. Never approve a request you do not understand.

5. Reporting problems
Report suspicious modules, unexpected behaviour and security vulnerabilities through the Rustite project's official issue or security-reporting channels. Include the module name and version when possible, but do not publish private information or secrets.

6. Availability and liability
Rustite aims to operate a safer marketplace but cannot guarantee that every third-party module is safe, available or compatible. These terms do not remove consumer rights or protections that applicable law does not allow to be excluded.

By selecting Acknowledge, you confirm that you have seen this notice and understand the risks described above. This acknowledgement is stored locally on this installation and is not an endorsement of any individual module.
"""
        private const val KEY_ID = "rustite-marketplace-2026-12"
        private const val PINNED_PUBLIC_KEY = "MCowBQYDK2VwAyEAzSPRd1TMs62NQFvv4ah5tvBZirVhQLdqewDHMlT8rQo="
        private const val CATALOG_URL = "https://raw.githubusercontent.com/mohammedlway3-coder/Rustite-Modules/main/index.json"
        private const val MAX_METADATA_BYTES = 256L * 1024L
        private const val MAX_ARTIFACT_BYTES = 120L * 1024L * 1024L
    }
}