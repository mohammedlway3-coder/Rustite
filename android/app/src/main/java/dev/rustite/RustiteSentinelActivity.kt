package dev.rustite

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * First Sentinel Security Centre release.
 *
 * This scan is deliberately read-only. It inspects Rustite's installed package
 * metadata, Android-enforced signer metadata, app security flags, declared
 * camera/microphone permission state, and the local authenticator vault.
 * It does not claim to audit arbitrary installed apps or marketplace modules.
 */
class RustiteSentinelActivity : ComponentActivity() {
    private data class Check(
        val section: String,
        val title: String,
        val state: String,
        val detail: String,
        val risk: Int = 0
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val red = android.graphics.Color.rgb(229, 57, 69)
    private val backgroundColor = android.graphics.Color.rgb(10, 10, 14)
    private val panel = android.graphics.Color.rgb(24, 24, 29)
    private val white = android.graphics.Color.rgb(242, 242, 245)
    private val muted = android.graphics.Color.rgb(166, 158, 164)
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var runButton: Button
    private var scanRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        buildScreen()
        showPreviousScan()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(backgroundColor)
            isFillViewport = true
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(28))
        }
        scroll.addView(content)
        setContentView(scroll)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(button("‹", false) { finish() }, LinearLayout.LayoutParams(dp(46), dp(46)))
        header.addView(TextView(this).apply {
            text = "RUSTITE  /  SENTINEL"
            textSize = 15f
            letterSpacing = 0.08f
            setTextColor(red)
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        content.addView(header)

        content.addView(label("SECURITY CENTRE", 25f, white).apply {
            setPadding(0, dp(20), 0, dp(4))
        })
        content.addView(label(
            "A read-only health check for Rustite's own security foundations.",
            13f, muted
        ).apply { setPadding(0, 0, 0, dp(16)) })

        runButton = button("▶  RUN DEEP SCAN", true) { runDeepScan() }
        content.addView(runButton, LinearLayout.LayoutParams(-1, dp(54)).apply {
            bottomMargin = dp(12)
        })
        status = label("No scan has been run in this session.", 13f, muted)
        content.addView(status, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        })

        val scope = card()
        scope.addView(label("WHAT THIS VERSION CHECKS", 11f, red))
        scope.addView(label(
            "• Installed Rustite package and signer metadata\n" +
            "• Debug, backup and cleartext-network flags\n" +
            "• Rustite APK file presence\n" +
            "• Camera and microphone permission state\n" +
            "• Encrypted local authenticator vault readability\n" +
            "• First-party companion discovery using fresh, permission-protected pings\n" +
            "• Companion package signer, enabled state, APK presence, and debug/backup flags after a valid response\n\n" +
            "A module that is missing, unresponsive, or fails identity checks is reported separately and is never treated as clean. Sentinel does not yet inventory every third-party Marketplace module, and deeper third-party analysis is not included in this first Sentinel scan. A clean result is not a guarantee that the device or app is malware-free.",
            12f, muted
        ).apply { setPadding(0, dp(8), 0, 0) })
        content.addView(scope)
    }

    private fun runDeepScan() {
        if (scanRunning) return
        scanRunning = true
        runButton.isEnabled = false
        runButton.text = "SCANNING…"
        status.text = "Inspecting local security state. No files or settings will be changed."
        worker.execute {
            val checks = try {
                performScan()
            } catch (error: Exception) {
                listOf(Check("SYSTEM INTEGRITY", "Deep Scan execution", "FAILED",
                    "The scan stopped safely: ${error.javaClass.simpleName}", 2))
            }
            val high = checks.count { it.risk >= 2 }
            val warnings = checks.count { it.risk == 1 }
            val stamp = System.currentTimeMillis()
            getSharedPreferences("rustite_sentinel", MODE_PRIVATE).edit()
                .putLong("last_scan_at", stamp)
                .putInt("last_scan_high", high)
                .putInt("last_scan_warnings", warnings)
                .putInt("last_scan_checks", checks.size)
                .apply()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                scanRunning = false
                runButton.isEnabled = true
                runButton.text = "↻  RUN DEEP SCAN AGAIN"
                status.text = when {
                    high > 0 -> "SCAN COMPLETE · $high high-risk finding(s) · $warnings warning(s)"
                    warnings > 0 -> "SCAN COMPLETE · $warnings warning(s) · no high-risk findings"
                    else -> "SCAN COMPLETE · no issues found in the checks performed"
                }
                status.setTextColor(if (high > 0) red else if (warnings > 0) 0xffffc36b.toInt() else 0xff7bd89b.toInt())
                renderChecks(checks, stamp)
            }
        }
    }

    private fun performScan(): List<Check> {
        val checks = mutableListOf<Check>()
        val appInfo = try {
            packageManager.getApplicationInfo(packageName, 0)
        } catch (error: Exception) {
            checks += Check("SYSTEM INTEGRITY", "Rustite package metadata", "FAILED",
                "Android could not read the installed package: ${error.javaClass.simpleName}", 3)
            return checks
        }

        @Suppress("DEPRECATION")
        val legacySignerFlag = PackageManager.GET_SIGNATURES
        val signerFlag = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            legacySignerFlag
        }
        val packageInfo = try {
            if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(
                    (signerFlag or PackageManager.GET_PERMISSIONS).toLong()
                ))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName,
                    signerFlag or PackageManager.GET_PERMISSIONS)
            }
        } catch (error: Exception) {
            null
        }

        if (packageInfo == null) {
            checks += Check("SYSTEM INTEGRITY", "Installed package metadata", "FAILED",
                "PackageManager could not return Rustite's package information.", 3)
        } else {
            checks += Check("SYSTEM INTEGRITY", "Package identity", "PASS",
                "${packageInfo.packageName} · version ${packageInfo.versionName ?: "unknown"}")

            val signers = signingCertificates(packageInfo)
            if (signers.isEmpty()) {
                checks += Check("SYSTEM INTEGRITY", "APK signer metadata", "FAILED",
                    "No signing certificate was returned by Android Package Manager.", 3)
            } else {
                val fingerprints = signers.map { cert ->
                    MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
                        .joinToString(":") { "%02X".format(it) }
                }
                checks += Check("SYSTEM INTEGRITY", "APK signer metadata", "PASS",
                    "Android reports ${signers.size} current signer(s). SHA-256: ${fingerprints.joinToString(" · ")}. Android verifies APK signatures during installation; this check does not independently compare the signer to an external Rustite release-key pin.")
            }
        }

        val debug = appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        checks += if (debug) Check("SYSTEM INTEGRITY", "Debuggable build", "WARNING",
            "This installed build is marked debuggable.", 1)
        else Check("SYSTEM INTEGRITY", "Debuggable build", "PASS",
            "The installed package is not marked debuggable.")

        val backup = appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0
        checks += if (backup) Check("SYSTEM INTEGRITY", "Android app backup", "WARNING",
            "Android reports backup enabled for this package.", 1)
        else Check("SYSTEM INTEGRITY", "Android app backup", "PASS",
            "Android backup is disabled for this package.")

        val cleartext = appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0
        checks += if (cleartext) Check("NETWORK POLICY", "Cleartext traffic", "HIGH RISK",
            "The installed package metadata permits cleartext network traffic.", 2)
        else Check("NETWORK POLICY", "Cleartext traffic", "PASS",
            "The installed package metadata does not opt into cleartext traffic.")

        val apkFiles = mutableListOf<String>()
        appInfo.sourceDir?.let { apkFiles.add(it) }
        appInfo.splitSourceDirs?.forEach { apkFiles.add(it) }
        val missingFiles = apkFiles.filterNot { File(it).isFile }
        checks += if (apkFiles.isNotEmpty() && missingFiles.isEmpty()) {
            Check("SYSTEM INTEGRITY", "Installed APK files", "PASS",
                "${apkFiles.size} base/split APK file(s) are present.")
        } else {
            Check("SYSTEM INTEGRITY", "Installed APK files", "WARNING",
                "Could not confirm every installed APK path. Android may restrict access to package files.", 1)
        }

        val requested = packageInfo?.requestedPermissions?.toSet().orEmpty()
        listOf(
            android.Manifest.permission.CAMERA to "Camera",
            android.Manifest.permission.RECORD_AUDIO to "Microphone"
        ).forEach { (permission, title) ->
            if (permission in requested) {
                val granted = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                checks += Check("PERMISSIONS", title, if (granted) "GRANTED" else "NOT GRANTED",
                    if (granted) "Rustite currently has this Android permission. Review it in Android settings if you do not expect to use the related feature."
                    else "The permission is declared but is not currently granted.")
            } else {
                checks += Check("PERMISSIONS", title, "NOT DECLARED",
                    "This permission is not declared by the installed package.")
            }
        }

        try {
            val entries = RustiteAuthenticatorVault(
                getSharedPreferences("rustite_authenticator_vault", MODE_PRIVATE)
            ).list()
            checks += Check("LOCAL DATA", "Authenticator vault", "PASS",
                "Encrypted vault authenticated successfully. ${entries.size} record(s) are present; secret values were not displayed.")
        } catch (error: Exception) {
            checks += Check("LOCAL DATA", "Authenticator vault", "WARNING",
                "The encrypted vault could not be read. Its data was not changed. ${error.javaClass.simpleName}", 1)
        }

        // Correlate the scan with Rustite's own sanitized diagnostic history.
        // Error entries are summarized, never copied into the Sentinel report.
        try {
            val logPrefs = getSharedPreferences("rustite_dev_console", MODE_PRIVATE)
            val raw = logPrefs.getString("entries", "[]") ?: "[]"
            val entries = org.json.JSONArray(raw)
            var errorCount = 0
            val sources = linkedSetOf<String>()
            val recentCutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            var recentErrors = 0
            val parser = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            parser.isLenient = false
            for (index in 0 until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                if (!item.optString("level").equals("ERROR", ignoreCase = true)) continue
                errorCount++
                val source = item.optString("source").take(60).ifBlank { "Unknown source" }
                sources.add(source)
                val stamp = try { parser.parse(item.optString("time"))?.time ?: 0L } catch (_: Exception) { 0L }
                if (stamp >= recentCutoff) recentErrors++
            }
            checks += when {
                recentErrors > 0 -> Check("RUSTITE DIAGNOSTICS", "Recent recorded errors", "WARNING",
                    "$recentErrors error event(s) were recorded in the last 24 hours. Sources include: ${sources.take(5).joinToString(", ")}. Open Developer Console for sanitized details.", 1)
                errorCount > 0 -> Check("RUSTITE DIAGNOSTICS", "Recorded error history", "INFO",
                    "$errorCount error event(s) remain in the local diagnostic history. No errors were timestamped in the last 24 hours.")
                else -> Check("RUSTITE DIAGNOSTICS", "Recorded error history", "PASS",
                    "No ERROR-level events were found in the stored Rustite diagnostic entries. This does not rule out Android process crashes that Rustite could not record.")
            }
            checks += Check("RUSTITE DIAGNOSTICS", "Diagnostic history coverage", "INFO",
                "The local console retains at most 250 entries. Event logging can be disabled; errors are recorded separately. Sentinel reads this history without changing it.")
        } catch (error: Exception) {
            checks += Check("RUSTITE DIAGNOSTICS", "Diagnostic history", "WARNING",
                "Rustite's local diagnostic history could not be parsed: ${error.javaClass.simpleName}. The log was not modified.", 1)
        }

        // Storage checks are read-only. Engine profile totals can include both
        // persistent website data and regenerable resources, so size alone is
        // reported as a diagnostic signal rather than treated as corruption.
        val storage = try {
            RustiteStorageManager.measure(this)
        } catch (error: Exception) {
            null
        }
        if (storage == null) {
            checks += Check("STORAGE HEALTH", "Storage accounting", "WARNING",
                "Rustite could not measure its managed storage directories. No files were changed. A later scan can retry.", 1)
        } else {
            val stat = try { android.os.StatFs(filesDir.absolutePath) } catch (_: Exception) { null }
            val freeBytes = stat?.availableBytes
            if (freeBytes == null) {
                checks += Check("STORAGE HEALTH", "Available device storage", "NOT VERIFIED",
                    "Android did not provide available-space information for Rustite's data volume.")
            } else {
                val freeLabel = RustiteStorageManager.formatBytes(freeBytes)
                checks += when {
                    freeBytes < 256L * 1024L * 1024L -> Check("STORAGE HEALTH", "Available device storage", "HIGH RISK",
                        "Only $freeLabel is available on the app data volume. Android may fail to save browser state or downloads.", 2)
                    freeBytes < 1024L * 1024L * 1024L -> Check("STORAGE HEALTH", "Available device storage", "WARNING",
                        "$freeLabel is available on the app data volume. Low free space can affect browser storage and updates.", 1)
                    else -> Check("STORAGE HEALTH", "Available device storage", "PASS",
                        "$freeLabel is available on the app data volume.")
                }
            }

            val cacheReady = cacheDir.isDirectory && cacheDir.canWrite()
            checks += if (cacheReady) Check("STORAGE HEALTH", "Android cache directory", "PASS",
                "Rustite's standard internal cache directory exists and is writable. Measured size: ${RustiteStorageManager.formatBytes(storage.internalCacheBytes)}.")
            else Check("STORAGE HEALTH", "Android cache directory", "WARNING",
                "Rustite's standard internal cache directory is missing or not writable. No repair was attempted.", 1)

            checks += Check("STORAGE HEALTH", "GeckoView profile footprint", "INFO",
                "${RustiteStorageManager.formatBytes(storage.geckoProfileBytes)} under files/mozilla. This includes persistent website data and engine-managed resources; it is not safe to classify or delete the whole profile as cache.")
            checks += Check("STORAGE HEALTH", "Android WebView footprint", "INFO",
                "${RustiteStorageManager.formatBytes(storage.webViewDataBytes)} under app_webview, including the measured resource cache of ${RustiteStorageManager.formatBytes(storage.websiteResourceCacheBytes)}. Cookies and site databases are kept separate from the explicit resource-cache clear.")
            checks += Check("STORAGE HEALTH", "Rustite-owned data footprint", "INFO",
                "Other app files: ${RustiteStorageManager.formatBytes(storage.otherFilesBytes)} · databases: ${RustiteStorageManager.formatBytes(storage.databaseBytes)} · preferences: ${RustiteStorageManager.formatBytes(storage.sharedPreferencesBytes)}.")
            if (storage.internalCacheBytes > 256L * 1024L * 1024L) {
                checks += Check("STORAGE HEALTH", "Internal cache growth", "WARNING",
                    "The standard Android cache is larger than 256 MB. Android can reclaim cache space; Sentinel does not delete it automatically.", 1)
            }
            if (storage.geckoProfileBytes > 1024L * 1024L * 1024L) {
                checks += Check("STORAGE HEALTH", "Large GeckoView profile", "WARNING",
                    "The GeckoView profile exceeds 1 GB. This can reflect site databases, downloads managed elsewhere, and browser resources. Review site data before considering any cleanup.", 1)
            }
        }

        // Sentinel first challenges each known first-party companion with a
        // fresh nonce. Only a valid response from the expected signed package
        // permits the lightweight installed-package checks below.
        val moduleResults = RustiteSentinelModuleProbe.scan(this)
        moduleResults.forEach { result ->
            checks += Check("MARKETPLACE MODULES", "${result.componentId} · liveness", result.state,
                result.detail, result.risk)
            if (result.state == "PING VERIFIED") {
                val moduleInfo = try {
                    packageManager.getApplicationInfo(result.packageName, 0)
                } catch (_: Exception) { null }
                if (moduleInfo == null) {
                    checks += Check("MARKETPLACE MODULES", "${result.componentId} · package metadata",
                        "FAILED", "The module answered its ping but Android could not read its installed package metadata.", 2)
                } else {
                    val enabled = moduleInfo.enabled
                    checks += Check("MARKETPLACE MODULES", "${result.componentId} · enabled state",
                        if (enabled) "PASS" else "DISABLED",
                        if (enabled) "Android reports the companion package enabled." else "Android reports the companion package disabled.", if (enabled) 0 else 1)
                    val debugModule = moduleInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
                    checks += Check("MARKETPLACE MODULES", "${result.componentId} · debuggable",
                        if (debugModule) "WARNING" else "PASS",
                        if (debugModule) "The installed companion is marked debuggable." else "The installed companion is not marked debuggable.", if (debugModule) 1 else 0)
                    val backupModule = moduleInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0
                    checks += Check("MARKETPLACE MODULES", "${result.componentId} · backup policy",
                        if (backupModule) "WARNING" else "PASS",
                        if (backupModule) "Android reports backup enabled for this companion." else "Android backup is disabled for this companion.", if (backupModule) 1 else 0)
                    val apkPresent = moduleInfo.sourceDir?.let { File(it).isFile } == true
                    checks += Check("MARKETPLACE MODULES", "${result.componentId} · APK file",
                        if (apkPresent) "PASS" else "WARNING",
                        if (apkPresent) "Android's reported base APK path exists." else "Could not confirm the companion base APK file.", if (apkPresent) 0 else 1)
                }
            }
        }
        checks += Check("MARKETPLACE MODULES", "Scan boundary", "LIMITED",
            "Sentinel checks the five first-party companion packages using signer matching, a fresh nonce challenge, and read-only Android package metadata. It does not execute module code, inspect private module data, or prove a module is harmless.")
        checks += Check("UPDATE SECURITY", "Update-chain audit", "NOT SCANNED",
            "A full audit of cached update metadata, delta artifacts and release-key pinning is not included in this Sentinel scan.")
        return checks
    }

    @Suppress("DEPRECATION")
    private fun signingCertificates(info: PackageInfo): List<android.content.pm.Signature> {
        return if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        } else {
            info.signatures?.toList().orEmpty()
        }
    }

    private fun showPreviousScan() {
        val prefs = getSharedPreferences("rustite_sentinel", MODE_PRIVATE)
        val last = prefs.getLong("last_scan_at", 0L)
        if (last == 0L) return
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(last))
        status.text = "LAST SCAN · $time · ${prefs.getInt("last_scan_checks", 0)} checks · ${prefs.getInt("last_scan_high", 0)} high-risk · ${prefs.getInt("last_scan_warnings", 0)} warning(s)"
        status.setTextColor(muted)
    }

    private fun renderChecks(checks: List<Check>, stamp: Long) {
        content.removeViews(6, content.childCount - 6)
        val grouped = checks.groupBy { it.section }
        grouped.forEach { (section, items) ->
            val box = card()
            box.addView(label(section, 11f, red))
            items.forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(10), 0, dp(8))
                }
                val title = TextView(this).apply {
                    text = "${item.title}  ·  ${item.state}"
                    textSize = 13f
                    setTextColor(when {
                        item.risk >= 2 -> red
                        item.risk == 1 -> 0xffffc36b.toInt()
                        item.state == "PASS" -> 0xff7bd89b.toInt()
                        else -> white
                    })
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                row.addView(title)
                row.addView(label(item.detail, 12f, muted).apply { setPadding(0, dp(4), 0, 0) })
                box.addView(row)
            }
            content.addView(box, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(10)
            })
        }
        content.addView(label(
            "Completed ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(stamp))}. Read-only scan: no settings, permissions, files, modules or account data were modified.",
            11f, muted
        ).apply { setPadding(dp(2), dp(14), dp(2), 0) })
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(panel)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), android.graphics.Color.rgb(65, 31, 38))
        }
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        setLineSpacing(dp(3).toFloat(), 1f)
    }

    private fun button(title: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = title
        isAllCaps = false
        textSize = 13f
        setTextColor(white)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (primary) red else panel)
            cornerRadius = dp(11).toFloat()
        }
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
