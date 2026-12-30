package dev.rustite

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Receives .void documents, stages the encrypted file, then enters the normal lock-gated app flow. */
class VoidWorkspaceOpenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source: Uri = intent.data ?: run {
            finish()
            return
        }
        lifecycleScope.launch {
            try {
                val ownerContext = currentCoroutineContext()
                withContext(Dispatchers.IO) {
                    stageVoidDocument(source) { !ownerContext.isActive }
                }
                if (RustiteLaunchGate.isGranted()) {
                    startActivity(Intent(this@VoidWorkspaceOpenActivity, VoidActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                } else {
                    // The normal launcher gateway enforces the existing app password before Void opens.
                    startActivity(Intent(this@VoidWorkspaceOpenActivity, MainActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        addCategory(Intent.CATEGORY_LAUNCHER)
                    })
                }
            } catch (_: CancellationException) {
                // The staging helper deletes an incomplete temporary file when cancelled.
            } catch (error: Exception) {
                Toast.makeText(
                    this@VoidWorkspaceOpenActivity,
                    "Could not open .void file: ${error.message ?: "unknown error"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                finish()
            }
        }
    }

    private fun stageVoidDocument(source: Uri, shouldCancel: () -> Boolean): File {
        require(source.scheme?.equals("content", ignoreCase = true) == true ||
            source.scheme?.equals("file", ignoreCase = true) == true) {
            "Rustite can only open a local document supplied by Android."
        }
        val stagingFile = File.createTempFile("pending-void-open-", ".void", cacheDir)
        var keepStaged = false
        try {
            contentResolver.openInputStream(source)?.use { input ->
                FileOutputStream(stagingFile).use { output ->
                    copyVoidInputBounded(input, output, MAX_VOID_FILE_BYTES, shouldCancel)
                    output.flush()
                    output.fd.sync()
                }
            } ?: throw IllegalStateException("Rustite could not read this file.")

            val pending = getSharedPreferences("rustite_void", MODE_PRIVATE)
            val previousPath = pending.getString("pending_open_path", null)
            if (!pending.edit().putString("pending_open_path", stagingFile.absolutePath).commit()) {
                throw IllegalStateException("Rustite could not safely queue this workspace.")
            }
            keepStaged = true
            deletePreviousStagedFile(previousPath, stagingFile)
            return stagingFile
        } finally {
            if (!keepStaged) stagingFile.delete()
        }
    }

    private fun deletePreviousStagedFile(rawPath: String?, current: File) {
        if (rawPath.isNullOrBlank()) return
        try {
            val previous = File(rawPath).canonicalFile
            val cacheRoot = cacheDir.canonicalFile
            val isOwnedStagingFile = previous.parentFile == cacheRoot &&
                (previous.name.startsWith("pending-void-open-") || previous.name == "pending-void-open.void")
            if (isOwnedStagingFile && previous != current.canonicalFile) previous.delete()
        } catch (_: Exception) {
            // A stale pointer is not allowed to make a successfully queued import fail.
        }
    }

    private companion object {
        const val MAX_VOID_FILE_BYTES = 256L * 1024L * 1024L
    }
}

/** Copies a bounded document; callers should discard the staging file if this throws. */
internal fun copyVoidInputBounded(
    input: InputStream,
    output: OutputStream,
    maxBytes: Long,
    shouldCancel: () -> Boolean = { Thread.currentThread().isInterrupted }
): Long {
    require(maxBytes >= 0) { "The file size limit is invalid." }
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    try {
        while (true) {
            val count = input.read(buffer)
            if (shouldCancel()) throw CancellationException("Void document staging was cancelled.")
            if (count < 0) break
            if (count == 0) {
                val single = input.read()
                if (single < 0) break
                require(total + 1 <= maxBytes) { "The file exceeds the $maxBytes-byte limit." }
                output.write(single)
                total++
                continue
            }
            require(total + count <= maxBytes) { "The file exceeds the $maxBytes-byte limit." }
            output.write(buffer, 0, count)
            total += count
        }
        return total
    } finally {
        buffer.fill(0)
    }
}
