package dev.rustite

import android.content.Context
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
    }
}
