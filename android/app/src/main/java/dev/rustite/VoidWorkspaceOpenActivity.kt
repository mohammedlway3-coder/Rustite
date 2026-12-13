package dev.rustite

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.io.File
import java.io.FileOutputStream

/** Receives .void documents, stages the encrypted file, then enters the normal lock-gated app flow. */
class VoidWorkspaceOpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source: Uri = intent.data ?: run {
            finish()
            return
        }
        try {
            val staged = File(cacheDir, "pending-void-open.void")
            contentResolver.openInputStream(source)?.use { input ->
                FileOutputStream(staged).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 256L * 1024L * 1024L) { "The .void file exceeds the 256 MB limit." }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            } ?: throw IllegalStateException("Rustite could not read this file.")
            getSharedPreferences("rustite_void", MODE_PRIVATE).edit()
                .putString("pending_open_path", staged.absolutePath)
                .apply()

            if (RustiteLaunchGate.isGranted()) {
                startActivity(Intent(this, VoidActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            } else {
                // The normal launcher gateway enforces the existing app password before Void opens.
                startActivity(Intent(this, MainActivity::class.java).apply {
                    action = Intent.ACTION_MAIN
                    addCategory(Intent.CATEGORY_LAUNCHER)
                })
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Could not open .void file: ${error.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }
}
