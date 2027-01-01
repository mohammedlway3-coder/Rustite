package dev.rustite

import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Process-wide Local API runtime shared by Rustite activities and Binder transports. */
internal object RustiteLocalApiRuntime {
    val sessions = RustiteLocalApiSessions()
    val broker = RustiteLocalApiBroker(sessions)

    fun configure(context: Context) {
        val app = context.applicationContext
        broker.registerHostService("component.list") { caller, _ ->
            val installed = linkedSetOf<String>()
            for ((packageName, componentId) in RustiteCompanionRegistry.entries()) {
                val present = runCatching {
                    app.packageManager.getPackageInfo(packageName, 0)
                }.isSuccess
                if (present) installed.add(componentId)
            }
            val extensionRoot = File(app.filesDir, "rustite-extensions")
            extensionRoot.listFiles()?.filter { it.isDirectory && File(it, "index.html").isFile }
                ?.forEach { installed.add(it.name) }
            JSONObject()
                .put("caller", caller)
                .put("components", JSONArray(installed.sorted()))
        }

        broker.registerHostService("device.info.read") { caller, _ ->
            JSONObject()
                .put("manufacturer", Build.MANUFACTURER)
                .put("model", Build.MODEL)
                .put("androidRelease", Build.VERSION.RELEASE)
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("caller", caller)
        }
        broker.registerHostService("network.status.read") { caller, _ ->
            val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities)
            JSONObject()
                .put("connected", capabilities != null)
                .put("wifi", capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
                .put("cellular", capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true)
                .put("ethernet", capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true)
                .put("validatedInternet", capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
                .put("metered", manager.isActiveNetworkMetered)
                .put("caller", caller)
        }
        broker.registerHostService("clipboard.write") { caller, params ->
            val text = params.getString("text")
            require(text.length <= 16 * 1024) { "clipboard_text_too_large" }
            val label = params.optString("label", "Rustite component").take(80)
            val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            JSONObject().put("written", true).put("characters", text.length).put("caller", caller)
        }
        broker.registerHostService("file.share") { caller, params ->
            val uri = android.net.Uri.parse(params.getString("contentUri"))
            require(uri.scheme == "content") { "invalid_content_uri" }
            val mime = app.contentResolver.getType(uri) ?: "application/octet-stream"
            val share = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            app.startActivity(Intent.createChooser(share, params.optString("title", "Share from Rustite"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            JSONObject().put("shareOpened", true).put("mimeType", mime).put("caller", caller)
        }

        broker.registerHostService("browser.open") { caller, params ->
            val url = params.getString("url")
            val destination = params.optString("destination", "tab")
            val launch = if (destination == "void") {
                Intent(app, VoidActivity::class.java)
                    .putExtra("rustite_void_add_url", url)
            } else {
                Intent(app, MainActivity::class.java)
                    .putExtra("rustite_open_browser", true)
                    .putExtra("rustite_open_url", url)
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(launch)
            JSONObject().put("opened", true).put("destination", destination).put("caller", caller)
        }
    }
}
