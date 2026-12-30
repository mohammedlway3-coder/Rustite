package dev.rustite

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class VoidWorkspaceArchiveTest {
    @Test
    fun discardRemovesOnlyNewlyCreatedVoidAssets() {
        val root = createTempDir(prefix = "rustite-void-import-test-")
        try {
            val assets = File(root, "void_assets").apply { mkdirs() }
            val importedAsset = File(assets, "${"a".repeat(64)}.bin").apply { writeText("imported") }
            val unrelatedAsset = File(assets, "keep-this.tmp").apply { writeText("keep") }
            val outsideAsset = File(root, "outside.bin").apply { writeText("outside") }
            val workspace = VoidWorkspaceArchive.Workspace(
                JSONArray(),
                JSONArray(),
                JSONObject(),
                assets,
                listOf(importedAsset, unrelatedAsset, outsideAsset)
            )

            VoidWorkspaceArchive.discard(workspace)

            assertFalse(importedAsset.exists())
            assertTrue(unrelatedAsset.exists())
            assertTrue(outsideAsset.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun discardIsSafeWhenCalledMoreThanOnce() {
        val root = createTempDir(prefix = "rustite-void-import-repeat-")
        try {
            val assets = File(root, "void_assets").apply { mkdirs() }
            val importedAsset = File(assets, "${"b".repeat(64)}.bin").apply { writeText("imported") }
            val workspace = VoidWorkspaceArchive.Workspace(
                JSONArray(),
                JSONArray(),
                JSONObject(),
                assets,
                listOf(importedAsset)
            )

            VoidWorkspaceArchive.discard(workspace)
            VoidWorkspaceArchive.discard(workspace)

            assertFalse(importedAsset.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
