package dev.rustite

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable encrypted Void workspace container.
 *
 * Wire format: 8-byte magic, 16-byte PBKDF2 salt, 12-byte GCM nonce,
 * then AES-256-GCM(ciphertext of a ZIP containing manifest.json and assets).
 */
internal object VoidWorkspaceArchive {
    private val MAGIC = "RVOID001".toByteArray(Charsets.US_ASCII)
    private const val MAX_ARCHIVE_BYTES = 256 * 1024 * 1024
    private const val ITERATIONS = 210_000
    private const val KEY_BITS = 256
    private val idPattern = Regex("^[a-f0-9]{64}$")

    data class Workspace(val cards: JSONArray, val nets: JSONArray, val camera: JSONObject)

    fun write(
        context: Context,
        destination: OutputStream,
        password: CharArray,
        cards: JSONArray,
        nets: JSONArray,
        camera: JSONObject
    ) {
        require(password.size >= 8) { "The export password must contain at least 8 characters." }
        val zipBytes = ByteArrayOutputStream()
        val assetIdsByUri = linkedMapOf<String, String>()
        val preparedCards = JSONArray()

        ZipOutputStream(zipBytes).use { zip ->
            for (index in 0 until cards.length()) {
                val original = cards.optJSONObject(index) ?: continue
                val card = JSONObject(original.toString())
                when (card.optString("type")) {
                    "image" -> {
                        val raw = card.optString("uri")
                        val assetId = addAsset(context, zip, raw, assetIdsByUri)
                        card.remove("uri")
                        card.put("assetId", assetId)
                    }
                    "note" -> {
                        val noteAssetId = addBytesAsset(
                            zip,
                            card.optString("text").toByteArray(Charsets.UTF_8)
                        )
                        card.remove("text")
                        card.put("noteAssetId", noteAssetId)
                        val oldImages = card.optJSONArray("images") ?: JSONArray()
                        val newImages = JSONArray()
                        for (i in 0 until oldImages.length()) {
                            newImages.put(addAsset(context, zip, oldImages.optString(i), assetIdsByUri))
                        }
                        card.put("images", newImages)
                    }
                }
                preparedCards.put(card)
            }
            val manifest = JSONObject()
                .put("format", "rustite-void")
                .put("version", 1)
                .put("createdAt", System.currentTimeMillis())
                .put("cards", preparedCards)
                .put("nets", JSONArray(nets.toString()))
                .put("camera", JSONObject(camera.toString()))
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.finish()
        }

        val plain = zipBytes.toByteArray()
        require(plain.size <= MAX_ARCHIVE_BYTES) { "Workspace is too large to export (256 MB limit)." }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(128, nonce))
        cipher.updateAAD(MAGIC)
        val encrypted = cipher.doFinal(plain)
        destination.write(MAGIC)
        destination.write(salt)
        destination.write(nonce)
        destination.write(encrypted)
        destination.flush()
        plain.fill(0)
        encrypted.fill(0)
    }

    fun read(context: Context, source: InputStream, password: CharArray): Workspace {
        require(password.size >= 8) { "The password must contain at least 8 characters." }
        val encoded = source.use { readBounded(it, MAX_ARCHIVE_BYTES + 64) }
        require(encoded.size > MAGIC.size + 16 + 12 + 16) { "This is not a valid Void workspace file." }
        require(encoded.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            "This file is not a Rustite Void workspace."
        }
        val saltStart = MAGIC.size
        val nonceStart = saltStart + 16
        val ciphertextStart = nonceStart + 12
        val salt = encoded.copyOfRange(saltStart, nonceStart)
        val nonce = encoded.copyOfRange(nonceStart, ciphertextStart)
        val ciphertext = encoded.copyOfRange(ciphertextStart, encoded.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(128, nonce))
        cipher.updateAAD(MAGIC)
        val plain = try {
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            throw IllegalArgumentException("The password is incorrect or the workspace file was damaged.")
        } finally {
            encoded.fill(0)
            ciphertext.fill(0)
        }

        var manifest: JSONObject? = null
        val extracted = linkedMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
                var total = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    require(entry.name == "manifest.json" || entry.name.matches(Regex("^assets/[a-f0-9]{64}\\.bin$"))) {
                        "The workspace contains an unsupported archive entry."
                    }
                    val bytes = readBounded(zip, MAX_ARCHIVE_BYTES - total)
                    total += bytes.size
                    require(total <= MAX_ARCHIVE_BYTES) { "The workspace exceeds the supported size limit." }
                    if (entry.name == "manifest.json") {
                        require(manifest == null) { "The workspace contains duplicate manifests." }
                        manifest = JSONObject(String(bytes, Charsets.UTF_8))
                    } else {
                        val id = entry.name.substringAfter("assets/").removeSuffix(".bin")
                        require(extracted.put(id, bytes) == null) { "The workspace contains duplicate assets." }
                    }
                    zip.closeEntry()
                }
            }
        } finally {
            plain.fill(0)
        }

        val root = manifest ?: throw IllegalArgumentException("The workspace manifest is missing.")
        require(root.optString("format") == "rustite-void" && root.optInt("version") == 1) {
            "This Void workspace version is not supported."
        }
        val cards = root.optJSONArray("cards") ?: JSONArray()
        val nets = root.optJSONArray("nets") ?: JSONArray()
        val camera = root.optJSONObject("camera") ?: JSONObject()
        val dockerIds = linkedSetOf<String>()
        for (i in 0 until cards.length()) {
            val card = cards.optJSONObject(i) ?: continue
            if (card.optString("type") == "docker") {
                val id = card.optString("id")
                require(id.isNotBlank()) { "A Docker card has an invalid identifier." }
                dockerIds.add(id)
            }
        }
        for (i in 0 until cards.length()) {
            val card = cards.optJSONObject(i) ?: continue
            if (card.optString("type") == "web") {
                val dockerId = card.optString("dockerId")
                require(dockerId.isBlank() || dockerIds.contains(dockerId)) {
                    "A website card refers to a Docker that is missing from the workspace."
                }
            }
        }
        for (i in 0 until nets.length()) {
            val net = nets.optJSONObject(i) ?: continue
            val members = net.optJSONArray("members") ?: continue
            var dockerCount = 0
            for (j in 0 until members.length()) {
                if (dockerIds.contains(members.optString(j))) dockerCount++
            }
            require(dockerCount <= 1) { "A Void connection cannot contain more than one Docker." }
        }

        val assetDirectory = java.io.File(context.filesDir, "void_assets").apply { mkdirs() }
        val staged = java.io.File(assetDirectory, ".import-${System.nanoTime()}").apply { mkdirs() }
        try {
            extracted.forEach { (id, bytes) ->
                require(idPattern.matches(id)) { "An asset identifier is invalid." }
                java.io.File(staged, "$id.bin").writeBytes(bytes)
                bytes.fill(0)
            }
            for (i in 0 until cards.length()) {
                val card = cards.optJSONObject(i) ?: continue
                when (card.optString("type")) {
                    "image" -> {
                        val id = card.optString("assetId")
                        require(idPattern.matches(id) && java.io.File(staged, "$id.bin").isFile) {
                            "A pinned image is missing from the workspace."
                        }
                        val finalFile = java.io.File(assetDirectory, "$id.bin")
                        val stagedFile = java.io.File(staged, "$id.bin")
                        if (finalFile.exists()) stagedFile.delete() else require(stagedFile.renameTo(finalFile)) {
                            "Could not install a workspace image."
                        }
                        card.remove("assetId")
                        card.put("uri", Uri.fromFile(finalFile).toString())
                    }
                    "note" -> {
                        val noteAssetId = card.optString("noteAssetId")
                        require(idPattern.matches(noteAssetId)) { "A note identifier is invalid." }
                        val noteFile = java.io.File(staged, "$noteAssetId.bin")
                        require(noteFile.isFile) { "A note's content asset is missing from the workspace." }
                        card.put("text", String(noteFile.readBytes(), Charsets.UTF_8))
                        noteFile.delete()
                        card.remove("noteAssetId")
                        val refs = card.optJSONArray("images") ?: JSONArray()
                        val localUris = JSONArray()
                        for (j in 0 until refs.length()) {
                            val id = refs.optString(j)
                            require(idPattern.matches(id)) { "A note image identifier is invalid." }
                            val finalFile = java.io.File(assetDirectory, "$id.bin")
                            val stagedFile = java.io.File(staged, "$id.bin")
                            if (!finalFile.exists()) {
                                require(stagedFile.isFile && stagedFile.renameTo(finalFile)) {
                                    "A note image is missing from the workspace."
                                }
                            }
                            localUris.put(Uri.fromFile(finalFile).toString())
                        }
                        card.put("images", localUris)
                    }
                    "web" -> {
                        val url = card.optString("url")
                        require(url.startsWith("https://") || url.startsWith("http://")) {
                            "A website card has an invalid address."
                        }
                    }
                    "docker" -> {
                        require(card.optString("id").isNotBlank()) { "A Docker card has an invalid identifier." }
                        card.put("name", card.optString("name", "Docker").take(32))
                    }
                    else -> throw IllegalArgumentException("The workspace contains an unknown card type.")
                }
            }
            return Workspace(cards, nets, camera)
        } finally {
            staged.deleteRecursively()
        }
    }

    private fun addBytesAsset(zip: ZipOutputStream, bytes: ByteArray): String {
        val id = MessageDigest.getInstance("SHA-256")
            .digest(ByteArray(32).also { SecureRandom().nextBytes(it) })
            .joinToString("") { "%02x".format(it) }
        zip.putNextEntry(ZipEntry("assets/$id.bin"))
        zip.write(bytes)
        zip.closeEntry()
        bytes.fill(0)
        return id
    }

    private fun addAsset(
        context: Context,
        zip: ZipOutputStream,
        rawUri: String,
        idsByUri: MutableMap<String, String>
    ): String {
        require(rawUri.isNotBlank()) { "A workspace image has no source file." }
        idsByUri[rawUri]?.let { return it }
        val uri = Uri.parse(rawUri)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Rustite could not read one of the workspace images.")
        val bytes = input.use { readBounded(it, MAX_ARCHIVE_BYTES) }
        val digest = MessageDigest.getInstance("SHA-256")
        val id = digest.digest(ByteArray(32).also { SecureRandom().nextBytes(it) })
            .joinToString("") { "%02x".format(it) }
        zip.putNextEntry(ZipEntry("assets/$id.bin"))
        zip.write(bytes)
        zip.closeEntry()
        bytes.fill(0)
        idsByUri[rawUri] = id
        return id
    }

    private fun deriveKey(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        return try {
            val encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            SecretKeySpec(encoded, "AES").also { encoded.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        require(limit >= 0) { "The workspace exceeds the supported size limit." }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "The workspace exceeds the supported size limit." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
