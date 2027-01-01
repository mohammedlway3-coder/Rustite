package dev.rustite

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.widget.EditText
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
import java.util.Locale

/** Verified marketplace for independently published Rustite components. */
class ComponentStoreActivity : ComponentActivity() {
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var components: List<VerifiedComponent> = emptyList()
    private var busy = false
    private var storeTitleTapCount = 0
    private var lastStoreTitleTapAt = 0L
    private val developerPrefs by lazy { getSharedPreferences("rustite_developer_mods", MODE_PRIVATE) }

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
            contentDescription = "Rustite Store title"
            isClickable = true
            setOnClickListener {
                val now = SystemClock.elapsedRealtime()
                if (now - lastStoreTitleTapAt > 1800L) storeTitleTapCount = 0
                lastStoreTitleTapAt = now
                storeTitleTapCount++
                if (storeTitleTapCount >= 15) { storeTitleTapCount = 0; promptDeveloperUnlock() }
            }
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
        ensureMarketplaceTermsAccepted()
    }

    override fun onResume() {
        super.onResume()
        if (marketplaceTermsPrefs.getBoolean("cloud_pending", false)) syncMarketplaceAcknowledgement()
        if (::body.isInitialized && components.isNotEmpty() && !busy) renderCatalog()
    }

    private val marketplaceTermsPrefs by lazy {
        getSharedPreferences("rustite_marketplace_terms", MODE_PRIVATE)
    }

    private fun ensureMarketplaceTermsAccepted() {
        val localAccepted = marketplaceTermsPrefs.getBoolean(MARKETPLACE_TOS_LOCAL_ACK_KEY, false)
        val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null) {
            if (localAccepted) loadCatalog() else showMarketplaceTermsDialog()
            return
        }
        val document = com.google.firebase.firestore.FirebaseFirestore.getInstance()
            .collection("rustiteUsers").document(user.uid)
        document.get().addOnSuccessListener { snapshot ->
            if (hasCurrentMarketplaceAcknowledgement(snapshot)) {
                marketplaceTermsPrefs.edit().putBoolean(MARKETPLACE_TOS_LOCAL_ACK_KEY, true).putBoolean("cloud_pending", false).apply()
                loadCatalog()
            } else if (localAccepted) {
                syncMarketplaceAcknowledgement(); loadCatalog()
            } else showMarketplaceTermsDialog()
        }.addOnFailureListener {
            if (localAccepted) { syncMarketplaceAcknowledgement(); loadCatalog() }
            else showMarketplaceTermsDialog()
        }
    }

    private fun showMarketplaceTermsDialog() {
        val summary = "Third-party modules are independently created and may contain unsafe or malicious code. Rustite moderators and automated checks can miss harmful modules, so Marketplace verification is not a safety guarantee. Review each module's requested permissions and only activate modules you trust."
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Rustite Marketplace Safety Notice")
            .setMessage(summary)
            .setNeutralButton("View TOS", null)
            .setNegativeButton("No thanks") { _, _ -> finish() }
            .setPositiveButton("Acknowledge") { _, _ ->
                marketplaceTermsPrefs.edit().putBoolean(MARKETPLACE_TOS_LOCAL_ACK_KEY, true).putBoolean("cloud_pending", true).apply()
                syncMarketplaceAcknowledgement()
                loadCatalog()
            }
            .setCancelable(false).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                android.app.AlertDialog.Builder(this).setTitle("Rustite Marketplace Terms")
                    .setMessage(MARKETPLACE_TOS).setPositiveButton("Back", null).show()
            }
        }
        dialog.show()
    }

    private fun hasCurrentMarketplaceAcknowledgement(
        snapshot: com.google.firebase.firestore.DocumentSnapshot
    ): Boolean = isCurrentMarketplaceTermsAcknowledgement(
        acknowledged = snapshot.getBoolean("marketplaceTosAcknowledged"),
        version = snapshot.getLong("marketplaceTosVersion"),
        hasServerTimestamp = snapshot.getTimestamp("marketplaceTosAcknowledgedAt") != null
    )

    private fun syncMarketplaceAcknowledgement() {
        val user = try { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null } ?: return
        val firestore = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        val document = firestore.collection("rustiteUsers").document(user.uid)
        firestore.runTransaction { transaction ->
            val snapshot = transaction.get(document)
            if (!hasCurrentMarketplaceAcknowledgement(snapshot)) {
                transaction.set(document, mapOf(
                    "marketplaceTosAcknowledged" to true,
                    "marketplaceTosVersion" to MARKETPLACE_TOS_VERSION,
                    "marketplaceTosAcknowledgedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                ), com.google.firebase.firestore.SetOptions.merge())
            }
            true
        }.addOnSuccessListener {
            document.get().addOnSuccessListener { snapshot ->
                if (hasCurrentMarketplaceAcknowledgement(snapshot))
                    marketplaceTermsPrefs.edit().putBoolean("cloud_pending", false).apply()
            }
        }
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
            validateTrustedMarketplaceUrl(manifestUrl)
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
            validateTrustedMarketplaceUrl(artifactUrl)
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
        if (developerPrefs.getBoolean("developer_mods_enabled", false)) renderDeveloperCategory()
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
                val installed = webComponentInstalled(component.id)
                if (installed) {
                    addAction(card, "Open in Rustite") { openWebComponent(component.id) }
                    addAction(card, "Reinstall extension") { installWebComponent(component) }
                } else {
                    addAction(card, "Install in Rustite") { installWebComponent(component) }
                }
                card.addView(infoText("Runs only inside Rustite's isolated extension host. It is not handed to Chrome or an external HTML viewer."))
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

    private fun webComponentInstalled(componentId: String): Boolean {
        if (!componentId.matches(Regex("^[a-z][a-z0-9]*(\\.[a-z0-9-]+){1,5}$"))) return false
        val root = File(filesDir, "rustite-extensions/$componentId").canonicalFile
        val entry = File(root, "index.html").canonicalFile
        return entry.isFile && entry.toPath().startsWith(root.toPath())
    }

    private fun openWebComponent(componentId: String) {
        if (!webComponentInstalled(componentId)) {
            status.text = "Extension is not installed."
            return
        }
        startActivity(Intent(this, RustiteWebComponentActivity::class.java)
            .putExtra(RustiteWebComponentActivity.EXTRA_COMPONENT_ID, componentId))
    }

    private fun installWebComponent(component: VerifiedComponent) {
        if (busy) return
        busy = true
        status.text = "Downloading and verifying Rustite extension…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { downloadAndExtractWebComponent(component) }
            }
            busy = false
            result.onSuccess {
                status.text = "Extension installed inside Rustite."
                renderCatalog()
                openWebComponent(component.id)
            }.onFailure {
                status.text = "Extension installation failed: ${it.message ?: "verification error"}"
            }
        }
    }

    private fun downloadAndExtractWebComponent(component: VerifiedComponent) {
        val bytes = httpsGet(component.artifactUrl, MAX_ARTIFACT_BYTES)
        require(bytes.size.toLong() == component.artifactSize) { "Extension archive size mismatch" }
        require(sha256(bytes) == component.artifactSha256) { "Extension archive checksum mismatch" }
        val parent = File(filesDir, "rustite-extensions").apply { mkdirs() }.canonicalFile
        val staging = File(parent, ".install-${component.id.replace('.', '_')}-${System.nanoTime()}").canonicalFile
        require(staging.toPath().startsWith(parent.toPath())) { "Invalid extension staging path" }
        staging.mkdirs()
        var total = 0L
        var count = 0
        try {
            java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
                while (true) {
                    val item = zip.nextEntry ?: break
                    count++
                    require(count <= MAX_WEB_ENTRIES) { "Extension contains too many files" }
                    val name = item.name
                    val pathParts = name.split('/').let { parts ->
                        if (parts.lastOrNull().isNullOrEmpty()) parts.dropLast(1) else parts
                    }
                    require(name.isNotBlank() && !name.startsWith("/") && !name.startsWith("\\\\") &&
                        pathParts.isNotEmpty() && pathParts.none { it == ".." || it.isBlank() }) {
                        "Unsafe extension archive path"
                    }
                    val output = File(staging, name).canonicalFile
                    require(output.toPath().startsWith(staging.toPath())) { "Extension archive path escaped its directory" }
                    if (item.isDirectory) output.mkdirs() else {
                        output.parentFile?.mkdirs()
                        output.outputStream().buffered().use { stream ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                total += read
                                require(total <= MAX_WEB_UNPACKED_BYTES) { "Unpacked extension exceeds size limit" }
                                stream.write(buffer, 0, read)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
            require(File(staging, "index.html").isFile) { "Extension archive must contain index.html at its root" }
            val destination = File(parent, component.id).canonicalFile
            require(destination.toPath().startsWith(parent.toPath())) { "Invalid extension destination" }
            val previous = File(parent, ".previous-${component.id.replace('.', '_')}")
            if (previous.exists()) previous.deleteRecursively()
            if (destination.exists()) require(destination.renameTo(previous)) { "Could not stage existing extension" }
            if (!staging.renameTo(destination)) {
                if (previous.exists()) previous.renameTo(destination)
                error("Could not activate installed extension")
            }
            previous.deleteRecursively()
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        }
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
        val connection = openTrustedHttpsConnection(
            component.artifactUrl,
            connectTimeoutMs = 15000,
            readTimeoutMs = 45000
        )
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

    private fun openTrustedHttpsConnection(
        rawUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): HttpURLConnection {
        var current = validateTrustedMarketplaceUrl(rawUrl)
        for (redirectCount in 0..MAX_REDIRECTS) {
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Rustite-Marketplace/1")
            }
            try {
                connection.connect()
                val code = connection.responseCode
                if (code !in REDIRECT_CODES) return connection

                val location = connection.getHeaderField("Location")
                connection.disconnect()
                require(!location.isNullOrBlank()) { "Marketplace redirect did not include a destination" }
                require(redirectCount < MAX_REDIRECTS) { "Marketplace resource redirected too many times" }
                current = validateTrustedMarketplaceUrl(URL(current, location).toString())
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
        }
        error("Marketplace resource redirected too many times")
    }

    private fun httpsGet(rawUrl: String, maxBytes: Long): ByteArray {
        val connection = openTrustedHttpsConnection(
            rawUrl,
            connectTimeoutMs = 15000,
            readTimeoutMs = 30000
        )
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


    private fun promptDeveloperUnlock() {
        val input = EditText(this).apply {
            hint = "Developer passcode"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Developer access")
            .setMessage("Enter the developer access code to reveal the hidden category.")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unlock", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (input.text.toString() == DEVELOPER_ACCESS_CODE) {
                    dialog.dismiss()
                    val tosRead = developerPrefs.getBoolean("developer_tos_read_v$DEVELOPER_TOS_VERSION", false)
                    val warningRead = developerPrefs.getBoolean("developer_warning_ack_v$DEVELOPER_TOS_VERSION", false)
                    if (tosRead && warningRead) {
                        developerPrefs.edit().putBoolean("developer_mods_enabled", true).apply()
                        renderCatalog()
                    } else showDeveloperTerms()
                } else input.error = "Incorrect passcode"
            }
        }
        dialog.show()
    }

    private fun showDeveloperTerms() {
        val termsText = """RUSTITE DEVELOPER MODIFICATIONS TERMS · VERSION $DEVELOPER_TOS_VERSION

READ THIS BEFORE ACTIVATING DEVELOPER MODIFICATIONS

1. PURPOSE AND EXPERIMENTAL STATUS
Developer modifications are experimental tools for testing, diagnostics and advanced configuration. They are not ordinary Marketplace components and may behave differently across Android versions and device manufacturers.

2. PERMISSIONS AND DATA
A modification may request Android permissions, inspect information that Android makes available to Rustite, communicate over the network, or change Rustite preferences. Only grant permissions that are necessary and that you understand. Never provide passwords, authenticator secrets, recovery codes or private files to an untrusted modification.

3. STABILITY AND DATA-LOSS RISK
Experimental modifications can cause crashes, battery use, increased storage use, loss of unsaved Rustite state, corrupted app configuration, or loss of data they are explicitly permitted to change. Back up important Rustite data before testing. Rustite's verification checks do not prove that a modification is harmless.

4. ROOT MODE
Root Mode is not Android root. It is a higher-control administration area for Rustite and its installed components. It cannot bypass Android's sandbox, grant itself system privileges, or silently modify protected resources. Controls that require Android privileges must be approved through Android's own interfaces. Future features that require genuine device root would be clearly labelled and separately reviewed.

5. SCANNERS
Advanced scanners inspect only the areas and metadata explicitly described on their screen. A clean result is not proof that the device is malware-free. Scans in this release are read-only and do not delete, quarantine, repair or disable apps.

7. USER CONTROL
You choose whether to enable each available tool. You can leave this category at any time. Do not use experimental tools on a device or data you do not own or have permission to inspect.

8. NO SAFETY GUARANTEE
Developer modifications are provided as experimental software. Keep Android updated, review permission prompts, and stop using a tool if its behaviour is unexpected. These terms do not remove rights or protections that cannot legally be excluded.

By continuing, you confirm that you have reached the end of these terms and understand the risks described above."""
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(TextView(this@ComponentStoreActivity).apply {
                text = termsText
                textSize = 13f
                setTextColor(0xFFE2E2E8.toInt())
                setPadding(dp(16), dp(12), dp(16), dp(20))
            })
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Developer Modifications · Terms of Use")
            .setView(scroll)
            .setNegativeButton("Decline") { _, _ ->
                developerPrefs.edit().putBoolean("developer_mods_enabled", false).apply()
            }
            .setPositiveButton("I have read and agree", null)
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            val agree = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            agree.isEnabled = false
            fun updateReadState() {
                val content = scroll.getChildAt(0)
                agree.isEnabled = content != null && content.bottom <= scroll.height + scroll.scrollY + dp(2)
            }
            scroll.setOnScrollChangeListener { _, _, _, _, _ -> updateReadState() }
            scroll.post { updateReadState() }
            agree.setOnClickListener {
                if (!agree.isEnabled) return@setOnClickListener
                developerPrefs.edit().putBoolean("developer_tos_read_v$DEVELOPER_TOS_VERSION", true).apply()
                dialog.dismiss()
                showDeveloperWarning()
            }
        }
        dialog.show()
    }

    private fun showDeveloperWarning() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Developer modifications can affect your device")
            .setMessage(
                "These tools are experimental. Depending on their permissions and device state, modifications may change Rustite settings, access permitted data, use network or storage, cause crashes, or lose unsaved app data. Future root-capable tools on rooted devices could affect protected system and private data. Root mode in this release is read-only and does not execute privileged actions.\n\n" +
                    "Advanced scans in this release are read-only and cannot guarantee detection of every threat. Continue only if you understand these limits."
            )
            .setNegativeButton("Not now") { _, _ ->
                developerPrefs.edit().putBoolean("developer_mods_enabled", false).apply()
            }
            .setPositiveButton("Enable developer category") { _, _ ->
                developerPrefs.edit()
                    .putBoolean("developer_warning_ack_v$DEVELOPER_TOS_VERSION", true)
                    .putBoolean("developer_mods_enabled", true)
                    .apply()
                renderCatalog()
            }
            .setCancelable(false)
            .show()
    }

    private fun renderDeveloperCategory() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF211A24.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFFB04C68.toInt())
            }
        }
        card.addView(TextView(this).apply {
            text = "⌘  DEVELOPER"
            textSize = 19f
            letterSpacing = 0.08f
            setTextColor(0xFFFF829B.toInt())
        })
        card.addView(infoText("Advanced diagnostics and administrative controls for Rustite and its installed components."))
        addAction(card, "Open Root Mode control centre") { showRootModeDashboard() }
        addAction(card, "Run Advanced Sentinel Scan") {
            startActivity(Intent(this, RustiteSentinelActivity::class.java))
        }
        addAction(card, "Developer environment report") { showDeveloperEnvironmentReport() }
        addAction(card, "Disable developer category") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Disable developer tools?")
                .setMessage("The hidden Developer category will be locked again. Root Mode will also be locked.")
                .setNegativeButton("Keep enabled", null)
                .setPositiveButton("Disable") { _, _ ->
                    developerPrefs.edit()
                        .putBoolean("developer_mods_enabled", false)
                        .putBoolean("root_mode_enabled", false)
                        .apply()
                    renderCatalog()
                }
                .show()
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
    }

    private fun showRootModeDashboard() {
        val enabled = developerPrefs.getBoolean("root_mode_enabled", false)
        if (!enabled) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Enable Root Mode?")
                .setMessage(
                    "Root Mode unlocks deeper controls over Rustite itself and components installed through Rustite Store. " +
                    "It does not grant Android root privileges or bypass Android's app sandbox. Some controls open Android's own settings screens."
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Enable Root Mode") { _, _ ->
                    developerPrefs.edit().putBoolean("root_mode_enabled", true).apply()
                    showRootModeDashboard()
                }
                .show()
            return
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        panel.addView(infoText("ROOT MODE ACTIVE · Rustite-level administration. Android still controls protected system operations."))
        val installed = components.filter {
            it.componentType == "android_app" && installedComponent(it.packageName) != null
        }
        panel.addView(infoText("Installed Store components: ${installed.size}"))
        installed.forEach { component ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF19191F.toInt())
                    cornerRadius = dp(10).toFloat()
                }
            }
            row.addView(TextView(this).apply {
                text = component.name + " · " + component.packageName
                textSize = 13f
                setTextColor(0xFFF0F0F3.toInt())
            })
            addAction(row, "Manage component in Android") { openPackageControls(component.packageName) }
            panel.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
        if (installed.isEmpty()) panel.addView(infoText("No Android app components from the current Store catalog are installed."))

        addAction(panel, "Rustite app controls and permissions") { openPackageControls(packageName) }
        addAction(panel, "Rustite storage overview") { showRustiteStorageOverview() }
        addAction(panel, "Refresh component inventory") { showRootModeDashboard() }
        addAction(panel, "Lock Root Mode") {
            developerPrefs.edit().putBoolean("root_mode_enabled", false).apply()
            android.app.AlertDialog.Builder(this)
                .setTitle("Root Mode locked")
                .setMessage("The Root Mode dashboard is locked. The Developer category remains available.")
                .setPositiveButton("OK", null)
                .show()
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Root Mode · Control Centre")
            .setView(panel)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun openPackageControls(targetPackage: String) {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$targetPackage")))
        } catch (_: Exception) {
            Toast.makeText(this, "Android app controls are unavailable on this device.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showRustiteStorageOverview() {
        fun sizeOf(file: File): Long {
            if (!file.exists()) return 0L
            if (file.isFile) return file.length()
            return file.listFiles()?.sumOf { sizeOf(it) } ?: 0L
        }
        val internal = sizeOf(filesDir)
        val cache = sizeOf(cacheDir)
        val external = getExternalFilesDir(null)?.let { sizeOf(it) } ?: 0L
        val details = "Rustite internal files: ${android.text.format.Formatter.formatFileSize(this, internal)}" +
            "\\nRustite cache: ${android.text.format.Formatter.formatFileSize(this, cache)}" +
            "\\nRustite external app files: ${android.text.format.Formatter.formatFileSize(this, external)}" +
            "\\n\\nThis is an inventory only. No files were changed or deleted."
        android.app.AlertDialog.Builder(this)
            .setTitle("Rustite storage overview")
            .setMessage(details)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showDeveloperEnvironmentReport() {
        val version = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val versionName = info.versionName ?: "unknown"
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            "$versionName ($versionCode)"
        } catch (_: Exception) { "unavailable" }
        val details = "Rustite version: " + version +
            "\nAndroid API: " + Build.VERSION.SDK_INT +
            "\nDevice ABI: " + Build.SUPPORTED_ABIS.joinToString() +
            "\nBuild tags: " + (Build.TAGS ?: "unknown") +
            "\nPackage: " + packageName +
            "\nDeveloper tools: read-only mode"
        android.app.AlertDialog.Builder(this)
            .setTitle("Developer environment report")
            .setMessage(details)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val MARKETPLACE_TOS = """RUSTITE MARKETPLACE TERMS AND SAFETY NOTICE

1. Third-party modules are independently developed and are not necessarily created, maintained, or controlled by the Rustite team.

2. Rustite moderators and automated checks make reasonable efforts to identify malicious or unsafe modules, but they may miss harmful content. A listing or valid publisher signature is not a guarantee that a module is safe.

3. Before activating a module, review its requested permissions and decide whether they are appropriate for its advertised functionality. Do not activate modules you do not trust.

4. Module permissions and material permission changes must be presented for review before activation. Users should report suspicious modules and security issues to the Rustite team.

5. Rustite cannot guarantee the behaviour of independently developed software. Nothing in these terms removes rights or protections that cannot legally be excluded."""

        // Easter-egg gate only; APK contents are inspectable and this is not a security boundary.
        private const val DEVELOPER_ACCESS_CODE = "M2823\\DD"
        private const val DEVELOPER_TOS_VERSION = 1
        private const val KEY_ID = "rustite-marketplace-2026-12"
        private const val PINNED_PUBLIC_KEY = "MCowBQYDK2VwAyEAzSPRd1TMs62NQFvv4ah5tvBZirVhQLdqewDHMlT8rQo="
        private const val CATALOG_URL = "https://raw.githubusercontent.com/mohammedlway3-coder/Rustite-Modules/main/index.json"
        private const val MAX_METADATA_BYTES = 256L * 1024L
        private const val MAX_WEB_ENTRIES = 120
        private const val MAX_WEB_UNPACKED_BYTES = 20L * 1024L * 1024L
        private const val MAX_ARTIFACT_BYTES = 120L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

private val TRUSTED_MARKETPLACE_HOSTS = setOf(
    "raw.githubusercontent.com",
    "github.com",
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com"
)

/** Accept only HTTPS URLs on the explicit Marketplace download host allowlist. */
internal fun validateTrustedMarketplaceUrl(rawUrl: String): URL {
    val url = URL(rawUrl)
    require(url.protocol.equals("https", ignoreCase = true)) {
        "Only HTTPS Marketplace resources are allowed"
    }
    require(url.userInfo.isNullOrEmpty()) { "Marketplace URLs must not contain user information" }
    require(url.port == -1 || url.port == 443) { "Marketplace URLs must use the standard HTTPS port" }
    require(url.host.lowercase(Locale.ROOT) in TRUSTED_MARKETPLACE_HOSTS) {
        "Marketplace URL host is not trusted"
    }
    return url
}
