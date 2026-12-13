package dev.rustite

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream

/**
 * Applies Rustite's signed-APK binary delta format. The patch reconstructs the
 * complete target APK byte-for-byte, including its Android signing block.
 * Output is staged and atomically renamed only after full structural validation.
 */
object ApkDeltaPatcher {
    private val MAGIC = byteArrayOf(0x52, 0x55, 0x53, 0x54, 0x44, 0x4c, 0x54, 0x31) // RUSTDLT1
    private const val COPY = 0
    private const val DATA = 1
    private const val MAX_OPERATIONS = 2_000_000
    private const val MAX_APK_BYTES = 1_500_000_000L

    fun apply(baseApk: File, deltaFile: File, outputApk: File) {
        require(baseApk.isFile && baseApk.length() > 0L) { "Installed base APK is missing" }
        require(deltaFile.isFile && deltaFile.length() > MAGIC.size) { "Delta file is missing" }
        outputApk.parentFile?.mkdirs()
        val staging = File(outputApk.parentFile, outputApk.name + ".partial")
        staging.delete()
        val raw = FileInputStream(deltaFile)
        try {
            val header = ByteArray(MAGIC.size)
            var read = 0
            while (read < header.size) {
                val count = raw.read(header, read, header.size - read)
                if (count < 0) throw IllegalStateException("Truncated delta header")
                read += count
            }
            require(header.contentEquals(MAGIC)) { "Unsupported delta format" }
            DataInputStream(BufferedInputStream(GZIPInputStream(raw))).use { input ->
                val targetLength = input.readLong()
                val operationCount = input.readInt()
                require(targetLength in 1..MAX_APK_BYTES) { "Invalid reconstructed APK size" }
                require(operationCount in 1..MAX_OPERATIONS) { "Invalid delta operation count" }
                RandomAccessFile(baseApk, "r").use { base ->
                    FileOutputStream(staging).use { fileOutput ->
                        val output = BufferedOutputStream(fileOutput)
                        run {
                            val buffer = ByteArray(64 * 1024)
                            var written = 0L
                            repeat(operationCount) {
                                when (input.readUnsignedByte()) {
                                    COPY -> {
                                        val offset = input.readLong()
                                        val length = input.readInt()
                                        require(offset >= 0L && length > 0 &&
                                            offset <= base.length() - length.toLong()) {
                                            "Delta references bytes outside the installed APK"
                                        }
                                        require(written + length.toLong() <= targetLength) {
                                            "Delta output exceeds expected size"
                                        }
                                        base.seek(offset)
                                        var remaining = length
                                        while (remaining > 0) {
                                            val count = base.read(buffer, 0, minOf(buffer.size, remaining))
                                            if (count < 0) throw IllegalStateException("Installed APK ended during patch")
                                            output.write(buffer, 0, count)
                                            remaining -= count
                                        }
                                        written += length.toLong()
                                    }
                                    DATA -> {
                                        val length = input.readInt()
                                        require(length > 0 && written + length.toLong() <= targetLength) {
                                            "Invalid literal data length"
                                        }
                                        var remaining = length
                                        while (remaining > 0) {
                                            val count = minOf(buffer.size, remaining)
                                            input.readFully(buffer, 0, count)
                                            output.write(buffer, 0, count)
                                            remaining -= count
                                        }
                                        written += length.toLong()
                                    }
                                    else -> throw IllegalStateException("Unknown delta operation")
                                }
                            }
                            require(written == targetLength) {
                                "Reconstructed APK length does not match the delta header"
                            }
                            require(input.read() == -1) { "Delta contains unexpected trailing records" }
                            output.flush()
                            fileOutput.fd.sync()
                            output.close()
                        }
                    }
                }
            }
            require(staging.length() in 1..MAX_APK_BYTES) { "Reconstructed APK has an invalid size" }
            if (outputApk.exists() && !outputApk.delete()) {
                throw IllegalStateException("Could not replace the previous staged update")
            }
            if (!staging.renameTo(outputApk)) {
                throw IllegalStateException("Could not finalize the reconstructed APK")
            }
        } catch (error: Exception) {
            staging.delete()
            throw error
        } finally {
            try { raw.close() } catch (_: Exception) { }
        }
    }
}
