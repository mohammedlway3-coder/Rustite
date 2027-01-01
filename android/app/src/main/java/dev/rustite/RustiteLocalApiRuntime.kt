package dev.rustite

import android.content.Context
import android.content.Intent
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
