package dev.rustite

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Rustite's first component Store.
 *
 * Only a pinned Ed25519 key can authorize catalog/manifests. APKs are separately
 * checked against their signed SHA-256, package name, version and signing cert.
 * Android's package installer remains responsible for installation approval.
 */
class ComponentStoreActivity : ComponentActivity() {
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var current: VerifiedComponent? = null
    private var busy = false

    private data class VerifiedComponent(
        val name: String,
        val version: String,
        val description: String,
        val manifestUrl: String,
        val packageName: String,
        val versionCode: Long,
        val minRustiteVersionCode: Long,
        val minAndroidApi: Int,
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
            setTextColor(0xFFF2F2F5.toInt()); gravity = android.view.Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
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
        loadCatalog()
    }

    override fun onResume() {
        super.onResume()
        if (::body.isInitialized && current != null && !busy) renderComponent(current!!)
    }

    private fun loadCatalog() {
        if (busy) return
        busy = true
        showMessage("Checking the signed component catalog…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { fetchAndVerifyComponent() }
            }
            busy = false
            result.onSuccess {
                current = it
                renderComponent(it)
            }.onFailure {
                current = null
                showMessage("The component catalog could not be verified. Nothing was downloaded.\n\n${it.message ?: "Network or verification error"}")
            }
        }
    }

    private fun fetchAndVerifyComponent(): VerifiedComponent {
        val catalogBytes = httpsGet(CATALOG_URL, MAX_METADATA_BYTES)
        val catalog = JSONObject(String(catalogBytes, Charsets.UTF_8))
        verifySignedJson(catalog)
        require(catalog.optInt("schemaVersion") == 1) { "Unsupported catalog version" }
        val components = catalog.optJSONArray("components") ?: error("Catalog has no component list")
        var entry: JSONObject? = null
        for (i in 0 until components.length()) {
            val item = components.optJSONObject(i) ?: continue
            if (item.optString("id") == COMPONENT_ID) { entry = item; break }
        }
        val selected = entry ?: error("COMMS-O1 is not listed in the verified catalog yet")
        val manifestUrl = selected.getString("manifestUrl")
        require(manifestUrl.startsWith("https://")) { "Manifest URL must use HTTPS" }
        val manifestBytes = httpsGet(manifestUrl, MAX_METADATA_BYTES)
        require(sha256(manifestBytes) == selected.getString("manifestSha256").lowercase()) {
            "Manifest checksum mismatch"
        }
        val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
        verifySignedJson(manifest)
        require(manifest.optInt("schemaVersion") == 1) { "Unsupported component manifest version" }
        require(manifest.getString("id") == COMPONENT_ID) { "Unexpected component identity" }
        require(manifest.getString("componentType") == "android_app") { "Component is not an Android app" }
        val compatibility = manifest.getJSONObject("compatibility")
        val minRustite = compatibility.getLong("minRustiteVersionCode")
        val minAndroid = compatibility.getInt("minAndroidApi")
        require(rustiteVersionCode() >= minRustite) { "This component requires a newer Rustite version" }
        require(Build.VERSION.SDK_INT >= minAndroid) { "This component requires a newer Android version" }
        val android = manifest.getJSONObject("android")
        val packageName = android.getString("packageName")
        require(packageName == EXPECTED_PACKAGE) { "Unexpected Android package identity" }
        val artifacts = manifest.getJSONObject("artifacts").getJSONObject("full")
        val artifactUrl = artifacts.getString("url")
        require(artifactUrl.startsWith("https://")) { "APK URL must use HTTPS" }
        val artifactSize = artifacts.getLong("sizeBytes")
        require(artifactSize in 1..MAX_APK_BYTES) { "APK size is outside the allowed limit" }
        val digest = artifacts.getString("sha256").lowercase()
        require(digest.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid APK checksum" }
        val cert = android.getString("signingCertificateSha256").lowercase()
        require(cert.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid APK signing certificate" }
        return VerifiedComponent(
            name = manifest.getString("name"),
            version = manifest.getString("version"),
            description = manifest.getString("description"),
            manifestUrl = manifestUrl,
            packageName = packageName,
            versionCode = android.getLong("versionCode"),
            minRustiteVersionCode = minRustite,
            minAndroidApi = minAndroid,
            artifactUrl = artifactUrl,
            artifactSize = artifactSize,
            artifactSha256 = digest,
            signingCertificateSha256 = cert
        )
    }

    private fun verifySignedJson(document: JSONObject) {
        val signatureObject = document.optJSONObject("signature") ?: error("Missing publisher signature")
        require(signatureObject.getString("algorithm") == "Ed25519") { "Unsupported signature algorithm" }
        require(signatureObject.getString("keyId") == KEY_ID) { "Untrusted signing key" }
        val signatureBytes = Base64.getDecoder().decode(signatureObject.getString("value"))
        val unsigned = JSONObject(document.toString())
        unsigned.remove("signature")
        val canonical = canonicalJson(unsigned).toByteArray(Charsets.UTF_8)
        val provider = BouncyCastleProvider()
        val publicKey = KeyFactory.getInstance("Ed25519", provider).generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(PINNED_PUBLIC_KEY))
        )
        val verifier = Signature.getInstance("Ed25519", provider)
        verifier.initVerify(publicKey)
        verifier.update(canonical)
        require(verifier.verify(signatureBytes)) { "Publisher signature is invalid" }
    }

    /**
     * Canonical JSON profile used by the component publisher. Manifest/catalog
     * schema values use strings, arrays, booleans, null and integers only.
     */
    private fun canonicalJson(value: Any?): String = when {
        value == null || value == JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().toList().sorted()
            .joinToString(",", "{", "}") { key ->
                JSONObject.quote(key) + ":" + canonicalJson(value.get(key))
            }
        value is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") {
            canonicalJson(value.get(it))
        }
        value is String -> JSONObject.quote(value)
        value is Boolean -> if (value) "true" else "false"
        value is Number -> {
            val raw = value.toString()
            require(!raw.contains('.') && !raw.contains('e', true)) { "Non-integer JSON numbers are not allowed" }
            raw.toLong().toString()
        }
        else -> error("Unsupported JSON value")
    }

    private fun renderComponent(component: VerifiedComponent) {
        body.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF19191F.toInt()); cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF6D2635.toInt())
            }
        }
        card.addView(TextView(this).apply {
            text = component.name; textSize = 22f; setTextColor(0xFFF4F4F6.toInt())
        })
        card.addView(TextView(this).apply {
            text = "ANDROID COMPANION  ·  v${component.version}"
            textSize = 10f; letterSpacing = 0.08f; setTextColor(0xFFE27A8B.toInt())
            setPadding(0, dp(5), 0, dp(12))
        })
        card.addView(TextView(this).apply {
            text = component.description; textSize = 13f; setTextColor(0xFFD0D0D7.toInt())
        })
        card.addView(TextView(this).apply {
            text = "Publisher signature verified · APK checksum verified before install · Android installer approval required"
            textSize = 11f; setTextColor(0xFF9B9BA6.toInt()); setPadding(0, dp(14), 0, dp(12))
        })
        val installed = installedComponent(component.packageName)
        when {
            installed == null -> addAction(card, "Download and install") { downloadAndInstall(component) }
            installed.certificateSha256 != component.signingCertificateSha256 ->
                card.addView(infoText("Installed app has a different signing identity. Update blocked to protect the existing installation."))
            installed.versionCode > component.versionCode ->
                addAction(card, "Open installed COMMS-O1") { openInstalled(component.packageName) }
            installed.versionCode == component.versionCode ->
                addAction(card, "Open COMMS-O1") { openInstalled(component.packageName) }
            else -> addAction(card, "Download update") { downloadAndInstall(component) }
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2))
        status.text = if (installed == null) "Catalog verified. COMMS-O1 is ready to install." else
            "Installed version: ${installed.versionCode}. Marketplace version: ${component.versionCode}."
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
        status.text = "Downloading and verifying COMMS-O1…"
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
                Toast.makeText(this@ComponentStoreActivity, "COMMS-O1 was not installed.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun downloadVerifiedApk(component: VerifiedComponent): File {
        val dir = File(filesDir, "updates").apply { mkdirs() }
        val target = File(dir, "comms-o1-${component.versionCode}.apk")
        val temporary = File(dir, "comms-o1-${component.versionCode}.apk.part")
        val url = URL(component.artifactUrl)
        require(url.protocol == "https") { "Only HTTPS APK downloads are allowed" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 45000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Rustite-ComponentStore/1")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "APK download HTTP ${connection.responseCode}" }
            val declared = connection.contentLengthLong
            if (declared > 0) require(declared == component.artifactSize) { "APK size header does not match the signed manifest" }
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= component.artifactSize && total <= MAX_APK_BYTES) { "APK download exceeded the signed size limit" }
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
        val cert = archiveCertificateSha256(archive)
        require(cert == component.signingCertificateSha256) { "APK signing certificate does not match the publisher manifest" }
        return target
    }

    private fun archiveCertificateSha256(info: PackageInfo): String {
         android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Rustite's first component Store.
 *
 * Only a pinned Ed25519 key can authorize catalog/manifests. APKs are separately
 * checked against their signed SHA-256, package name, version and signing cert.
 * Android's package installer remains responsible for installation approval.
 */
class ComponentStoreActivity : ComponentActivity() {
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var current: VerifiedComponent? = null
    private var busy = false

    private data class VerifiedComponent(
        val name: String,
        val version: String,
        val description: String,
        val manifestUrl: String,
        val packageName: String,
        val versionCode: Long,
        val minRustiteVersionCode: Long,
        val minAndroidApi: Int,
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
            setTextColor(0xFFF2F2F5.toInt()); gravity = android.view.Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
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
        loadCatalog()
    }

    override fun onResume() {
        super.onResume()
        if (::body.isInitialized && current != null && !busy) renderComponent(current!!)
    }

    private fun loadCatalog() {
        if (busy) return
        busy = true
        showMessage("Checking the signed component catalog…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { fetchAndVerifyComponent() }
            }
            busy = false
            result.onSuccess {
                current = it
                renderComponent(it)
            }.onFailure {
                current = null
                showMessage("The component catalog could not be verified. Nothing was downloaded.\n\n${it.message ?: "Network or verification error"}")
            }
        }
    }

    private fun fetchAndVerifyComponent(): VerifiedComponent {
        val catalogBytes = httpsGet(CATALOG_URL, MAX_METADATA_BYTES)
        val catalog = JSONObject(String(catalogBytes, Charsets.UTF_8))
        verifySignedJson(catalog)
        require(catalog.optInt("schemaVersion") == 1) { "Unsupported catalog version" }
        val components = catalog.optJSONArray("components") ?: error("Catalog has no component list")
        var entry: JSONObject? = null
        for (i in 0 until components.length()) {
            val item = components.optJSONObject(i) ?: continue
            if (item.optString("id") == COMPONENT_ID) { entry = item; break }
        }
        val selected = entry ?: error("COMMS-O1 is not listed in the verified catalog yet")
        val manifestUrl = selected.getString("manifestUrl")
        require(manifestUrl.startsWith("https://")) { "Manifest URL must use HTTPS" }
        val manifestBytes = httpsGet(manifestUrl, MAX_METADATA_BYTES)
        require(sha256(manifestBytes) == selected.getString("manifestSha256").lowercase()) {
            "Manifest checksum mismatch"
        }
        val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
        verifySignedJson(manifest)
        require(manifest.optInt("schemaVersion") == 1) { "Unsupported component manifest version" }
        require(manifest.getString("id") == COMPONENT_ID) { "Unexpected component identity" }
        require(manifest.getString("componentType") == "android_app") { "Component is not an Android app" }
        val compatibility = manifest.getJSONObject("compatibility")
        val minRustite = compatibility.getLong("minRustiteVersionCode")
        val minAndroid = compatibility.getInt("minAndroidApi")
        require(rustiteVersionCode() >= minRustite) { "This component requires a newer Rustite version" }
        require(Build.VERSION.SDK_INT >= minAndroid) { "This component requires a newer Android version" }
        val android = manifest.getJSONObject("android")
        val packageName = android.getString("packageName")
        require(packageName == EXPECTED_PACKAGE) { "Unexpected Android package identity" }
        val artifacts = manifest.getJSONObject("artifacts").getJSONObject("full")
        val artifactUrl = artifacts.getString("url")
        require(artifactUrl.startsWith("https://")) { "APK URL must use HTTPS" }
        val artifactSize = artifacts.getLong("sizeBytes")
        require(artifactSize in 1..MAX_APK_BYTES) { "APK size is outside the allowed limit" }
        val digest = artifacts.getString("sha256").lowercase()
        require(digest.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid APK checksum" }
        val cert = android.getString("signingCertificateSha256").lowercase()
        require(cert.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid APK signing certificate" }
        return VerifiedComponent(
            name = manifest.getString("name"),
            version = manifest.getString("version"),
            description = manifest.getString("description"),
            manifestUrl = manifestUrl,
            packageName = packageName,
            versionCode = android.getLong("versionCode"),
            minRustiteVersionCode = minRustite,
            minAndroidApi = minAndroid,
            artifactUrl = artifactUrl,
            artifactSize = artifactSize,
            artifactSha256 = digest,
            signingCertificateSha256 = cert
        )
    }

    private fun verifySignedJson(document: JSONObject) {
        val signatureObject = document.optJSONObject("signature") ?: error("Missing publisher signature")
        require(signatureObject.getString("algorithm") == "Ed25519") { "Unsupported signature algorithm" }
        require(signatureObject.getString("keyId") == KEY_ID) { "Untrusted signing key" }
        val signatureBytes = Base64.getDecoder().decode(signatureObject.getString("value"))
        val unsigned = JSONObject(document.toString())
        unsigned.remove("signature")
        val canonical = canonicalJson(unsigned).toByteArray(Charsets.UTF_8)
        val provider = BouncyCastleProvider()
        val publicKey = KeyFactory.getInstance("Ed25519", provider).generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(PINNED_PUBLIC_KEY))
        )
        val verifier = Signature.getInstance("Ed25519", provider)
        verifier.initVerify(publicKey)
        verifier.update(canonical)
        require(verifier.verify(signatureBytes)) { "Publisher signature is invalid" }
    }

    /**
     * Canonical JSON profile used by the component publisher. Manifest/catalog
     * schema values use strings, arrays, booleans, null and integers only.
     */
    private fun canonicalJson(value: Any?): String = when {
        value == null || value == JSONObject.NULL -> "null"
        value is JSONObject -> value.keys().asSequence().toList().sorted()
            .joinToString(",", "{", "}") { key ->
                JSONObject.quote(key) + ":" + canonicalJson(value.get(key))
            }
        value is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") {
            canonicalJson(value.get(it))
        }
        value is String -> JSONObject.quote(value)
        value is Boolean -> if (value) "true" else "false"
        value is Number -> {
            val raw = value.toString()
            require(!raw.contains('.') && !raw.contains('e', true)) { "Non-integer JSON numbers are not allowed" }
            raw.toLong().toString()
        }
        else -> error("Unsupported JSON value")
    }

    private fun renderComponent(component: VerifiedComponent) {
        body.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF19191F.toInt()); cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF6D2635.toInt())
            }
        }
        card.addView(TextView(this).apply {
            text = component.name; textSize = 22f; setTextColor(0xFFF4F4F6.toInt())
        })
        card.addView(TextView(this).apply {
            text = "ANDROID COMPANION  ·  v${component.version}"
            textSize = 10f; letterSpacing = 0.08f; setTextColor(0xFFE27A8B.toInt())
            setPadding(0, dp(5), 0, dp(12))
        })
        card.addView(TextView(this).apply {
            text = component.description; textSize = 13f; setTextColor(0xFFD0D0D7.toInt())
        })
        card.addView(TextView(this).apply {
            text = "Publisher signature verified · APK checksum verified before install · Android installer approval required"
            textSize = 11f; setTextColor(0xFF9B9BA6.toInt()); setPadding(0, dp(14), 0, dp(12))
        })
        val installed = installedComponent(component.packageName)
        when {
            installed == null -> addAction(card, "Download and install") { downloadAndInstall(component) }
            installed.certificateSha256 != component.signingCertificateSha256 ->
                card.addView(infoText("Installed app has a different signing identity. Update blocked to protect the existing installation."))
            installed.versionCode > component.versionCode ->
                addAction(card, "Open installed COMMS-O1") { openInstalled(component.packageName) }
            installed.versionCode == component.versionCode ->
                addAction(card, "Open COMMS-O1") { openInstalled(component.packageName) }
            else -> addAction(card, "Download update") { downloadAndInstall(component) }
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2))
        status.text = if (installed == null) "Catalog verified. COMMS-O1 is ready to install." else
            "Installed version: ${installed.versionCode}. Marketplace version: ${component.versionCode}."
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
        status.text = "Downloading and verifying COMMS-O1…"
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
                Toast.makeText(this@ComponentStoreActivity, "COMMS-O1 was not installed.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun downloadVerifiedApk(component: VerifiedComponent): File {
        val bytes = httpsGet(component.artifactUrl, component.artifactSize)
        require(bytes.size.toLong() == component.artifactSize) { "Downloaded APK size does not match the signed manifest" }
        require(sha256(bytes) == component.artifactSha256) { "Downloaded APK checksum mismatch" }
        val dir = File(filesDir, "updates").apply { mkdirs() }
        val target = File(dir, "comms-o1-${component.versionCode}.apk")
        target.writeBytes(bytes)
        val archive = packageManager.getPackageArchiveInfo(target.absolutePath, packageInfoFlags())
            ?: error("Downloaded file is not a valid APK")
        require(archive.packageName == component.packageName) { "APK package name does not match the manifest" }
        val archiveVersion = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        require(archiveVersion == component.versionCode) { "APK version code does not match the manifest" }
        val cert = archiveCertificateSha256(archive)
        require(cert == component.signingCertificateSha256) { "APK signing certificate does not match the publisher manifest" }
        return target
    }

    private fun installedComponent(packageName: String): InstalledComponent? = try {
        val info = packageManager.getPackageInfo(packageName, packageInfoFlags())
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        InstalledComponent(version, archiveCertificateSha256(info))
    } catch (_: PackageManager.NameNotFoundException) { null }

    private fun packageInfoFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun archiveCertificateSha256(info: PackageInfo): String {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else info.signatures
        val certificate = signatures?.firstOrNull()?.toByteArray() ?: error("APK signing certificate is missing")
        return sha256(certificate)
    }

    private fun openInstalled(packageName: String) {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) status.text = "COMMS-O1 is installed but has no launch activity."
        else startActivity(launch)
    }

    private fun httpsGet(rawUrl: String, maxBytes: Long): ByteArray {
        val url = URL(rawUrl)
        require(url.protocol == "https") { "Only HTTPS resources are allowed" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Rustite-ComponentStore/1")
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val declared = connection.contentLengthLong
            if (declared > 0) require(declared <= maxBytes) { "Remote file exceeds size limit" }
            return connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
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
        } finally { connection.disconnect() }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun rustiteVersionCode(): Long {
        val info = packageManager.getPackageInfo(packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    private fun addAction(parent: LinearLayout, label: String, action: () -> Unit) {
        val button = TextView(this).apply {
            text = label; textSize = 14f; gravity = android.view.Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt()); setPadding(dp(12), dp(12), dp(12), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF7C2638.toInt()); cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { action() }
        }
        parent.addView(button, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
    }

    private fun infoText(text: String) = TextView(this).apply {
        this.text = text; textSize = 12f; setTextColor(0xFFE6B6BF.toInt())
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
        private const val COMPONENT_ID = "dev.rustite.comms-o1"
        private const val EXPECTED_PACKAGE = "org.comms.o1"
        private const val KEY_ID = "rustite-component-2026-01"
        private const val PINNED_PUBLIC_KEY = "MCowBQYDK2VwAyEA32kxA4nrJq21TtZadTn4LdcKp6kBLm9d0QlcJWmtiH8="
        private const val CATALOG_URL = "https://raw.githubusercontent.com/mohammedlway3-coder/COMMS-O1/main/catalog/catalog.json"
        private const val MAX_METADATA_BYTES = 256L * 1024L
        private const val MAX_APK_BYTES = 120L * 1024L * 1024L
    }
}
