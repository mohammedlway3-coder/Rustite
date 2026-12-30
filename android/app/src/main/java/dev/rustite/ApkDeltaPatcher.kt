package dev.rustite

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Applies signed-APK deltas while preserving APK bytes and validating RUSTDLT2 hashes. */
object ApkDeltaPatcher {
    private val MAGIC_V1 = byteArrayOf(0x52, 0x55, 0x53, 0x54, 0x44, 0x4c, 0x54, 0x31)
    private val MAGIC_V2 = byteArrayOf(0x52, 0x55, 0x53, 0x54, 0x44, 0x4c, 0x54, 0x32)
    private const val COPY = 0
    private const val DATA = 1
    private const val MAX_OPERATIONS = 2_000_000
    private const val MAX_APK_BYTES = 1_500_000_000L

    fun apply(baseApk: File, deltaFile: File, outputApk: File) {
        require(baseApk.isFile && baseApk.length() in 1..MAX_APK_BYTES) { "Installed base APK is missing or invalid" }
        require(deltaFile.isFile && deltaFile.length() > 8L) { "Delta file is missing" }
        outputApk.parentFile?.mkdirs()
        val staging = File(outputApk.parentFile, outputApk.name + ".partial-" + Thread.currentThread().id)
        staging.delete()
        try {
            FileInputStream(deltaFile).use { raw ->
                val header = ByteArray(8)
                DataInputStream(BufferedInputStream(raw)).use { headerInput ->
                    headerInput.readFully(header)
                }
                if (!header.contentEquals(MAGIC_V1) && !header.contentEquals(MAGIC_V2)) {
                    throw SecurityException("Unsupported delta format")
                }
                FileInputStream(deltaFile).use { source ->
                    if (source.skip(8) != 8L) throw SecurityException("Truncated delta header")
                    DataInputStream(BufferedInputStream(GZIPInputStream(source))).use { input ->
                        val isV2 = header.contentEquals(MAGIC_V2)
                        val expectedBaseHash: ByteArray?
                        val expectedTargetHash: ByteArray?
                        val targetLength: Long
                        val operationCount: Int
                        if (isV2) {
                            val baseLength = input.readLong()
                            targetLength = input.readLong()
                            expectedBaseHash = ByteArray(32).also { input.readFully(it) }
                            expectedTargetHash = ByteArray(32).also { input.readFully(it) }
                            operationCount = input.readInt()
                            if (baseLength != baseApk.length() ||
                                !MessageDigest.isEqual(expectedBaseHash, sha256(baseApk))) {
                                throw SecurityException("Delta base APK size or SHA-256 mismatch")
                            }
                        } else {
                            targetLength = input.readLong()
                            operationCount = input.readInt()
                            expectedBaseHash = null
                            expectedTargetHash = null
                        }
                        require(targetLength in 1..MAX_APK_BYTES) { "Invalid reconstructed APK size" }
                        require(operationCount in 1..MAX_OPERATIONS) { "Invalid delta operation count" }
                        RandomAccessFile(baseApk, "r").use { base ->
                            FileOutputStream(staging).use { fileOutput ->
                                val output = BufferedOutputStream(fileOutput)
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
                                        else -> throw SecurityException("Unknown delta operation")
                                    }
                                }
                                require(written == targetLength) { "Reconstructed APK length does not match the delta header" }
                                require(input.read() == -1) { "Delta contains unexpected trailing records" }
                                output.flush()
                                fileOutput.fd.sync()
                            }
                        }
                        if (expectedTargetHash != null &&
                            !MessageDigest.isEqual(expectedTargetHash, sha256(staging))) {
                            throw SecurityException("Reconstructed APK SHA-256 mismatch")
                        }
                    }
                }
            }
            if (staging.length() !in 1..MAX_APK_BYTES) throw SecurityException("Reconstructed APK has an invalid size")
            try {
                Files.move(staging.toPath(), outputApk.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(staging.toPath(), outputApk.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Throwable) {
            staging.delete()
            throw error
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }
}
