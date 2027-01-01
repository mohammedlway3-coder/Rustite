package dev.rustite

import android.app.Application
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory

/** Installs App Check and preserves a sanitized fatal-crash report for the local developer console. */
class RustiteApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        RustiteLocalApiRuntime.configure(this)
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            PlayIntegrityAppCheckProviderFactory.getInstance()
        )
        installFatalCrashRecorder()
    }

    private fun installFatalCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val store = getSharedPreferences("rustite_dev_console", MODE_PRIVATE)
                val entries = org.json.JSONArray(store.getString("entries", "[]") ?: "[]")
                val detail = buildString {
                    append("Uncaught exception on thread: ")
                    append(thread.name)
                    append("\n")
                    append(android.util.Log.getStackTraceString(error))
                }
                val safeDetail = RustiteLogSanitizer.sanitize(detail).take(12000)
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                    .format(java.util.Date())
                entries.put(org.json.JSONObject()
                    .put("time", stamp)
                    .put("level", "FATAL")
                    .put("source", "Uncaught exception")
                    .put("detail", safeDetail))
                val trimmed = org.json.JSONArray()
                for (index in maxOf(0, entries.length() - 250) until entries.length()) {
                    trimmed.put(entries.getJSONObject(index))
                }
                store.edit().putString("entries", trimmed.toString()).commit()
            } catch (_: Throwable) {
                // Crash reporting must never prevent Android's original crash handler from running.
            }
            if (previous != null) previous.uncaughtException(thread, error)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
}
