package app.morphe.gui.data.repository

import app.morphe.engine.model.Release
import app.morphe.engine.model.ReleaseAsset
import app.morphe.engine.patches.PatchProvider
import app.morphe.engine.patches.RemotePatchSource
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Exercise the real GUI clear-cache entrypoint against a randomly isolated
 * test-only repository cache. Never touch any configured source or user APK.
 */
class GuiPatchCacheSignerRetentionTest {
    @Test
    fun `clearing UI downloads keeps signer refusal and metadata files`() {
        val path = "source-cache-regression-${UUID.randomUUID()}/fixture"
        val remote = object : RemotePatchSource {
            override val provider = PatchProvider.GITHUB
            override val repoPath = path
            override suspend fun listReleases(): Result<List<Release>> =
                Result.success(emptyList())
            override suspend fun fetchLatestFromManifest(prerelease: Boolean): Result<Release> =
                Result.failure(UnsupportedOperationException())
            override suspend fun downloadAsset(
                asset: ReleaseAsset,
                targetFile: File,
                onProgress: ((Long, Long?) -> Unit)?,
            ): Result<File> = Result.failure(UnsupportedOperationException())
        }
        val repo = PatchRepository(remote)
        val cache = repo.getCacheDir()
        try {
            val signer = cache.resolve("signing.key").apply { writeText("pinned-source-signer") }
            val refused = cache.resolve("refused-release").apply { writeText("test-rejection") }
            val userMetadata = cache.resolve("source-options.json").apply { writeText("keep") }
            val downloaded = cache.resolve("v1.0.0__bundle.mpp").apply { writeText("synthetic") }
            assertTrue(downloaded.isFile)
            assertTrue(repo.clearCache())
            assertFalse(downloaded.exists())
            assertEquals("pinned-source-signer", signer.readText())
            assertEquals("test-rejection", refused.readText())
            assertEquals("keep", userMetadata.readText())
        } finally {
            // Only our unpredictable synthetic test folder, never any configured source.
            cache.deleteRecursively()
        }
    }
}
