package app.morphe.engine.patches

import app.morphe.engine.model.Release
import app.morphe.engine.model.ReleaseAsset
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** Native read-only tests: no network requests, user cache changes or signer enrollment. */
class PatchRepositoryManifestFailureCacheTest {
    private class Remote : RemotePatchSource {
        override val provider = PatchProvider.GITHUB
        override val repoPath = "read-only-test/manifest-negative-cache"
        val manifestCalls = mutableMapOf<Boolean, Int>()
        var releaseCalls = 0

        override suspend fun listReleases(): Result<List<Release>> {
            releaseCalls++
            return Result.success(listOf(
                Release(
                    tagName = "v2.5.0",
                    assets = listOf(ReleaseAsset(name = "patches-2.5.0.mpp",
                        downloadUrl = "https://example.invalid/patches-2.5.0.mpp")),
                ),
                Release(
                    tagName = "v2.6.0-dev.7", isPrerelease = true,
                    assets = listOf(ReleaseAsset(name = "patches-2.6.0-dev.7.mpp",
                        downloadUrl = "https://example.invalid/patches-2.6.0-dev.7.mpp")),
                ),
            ))
        }

        override suspend fun fetchLatestFromManifest(prerelease: Boolean): Result<Release> {
            manifestCalls[prerelease] = (manifestCalls[prerelease] ?: 0) + 1
            return Result.failure(IllegalStateException("manifest is absent"))
        }

        override suspend fun downloadAsset(
            asset: ReleaseAsset,
            targetFile: File,
            onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?,
        ): Result<File> = Result.failure(IllegalStateException("No downloads in this test"))
    }

    @Test
    fun `a manifest failure is cached per channel but does not suppress release API fallback`() = runBlocking {
        val remote = Remote()
        val repo = PatchRepository(remote)
        assertEquals("v2.5.0", repo.getLatestStableRelease().getOrThrow()?.tagName)
        assertEquals("v2.5.0", repo.getLatestStableRelease().getOrThrow()?.tagName)
        assertEquals(1, remote.manifestCalls[false])
        assertEquals(1, remote.releaseCalls)
        assertEquals("v2.6.0-dev.7", repo.getLatestDevRelease().getOrThrow()?.tagName)
        assertEquals(1, remote.manifestCalls[true])
        assertEquals(1, remote.manifestCalls[false])
    }

    @Test
    fun `an explicit refresh retries the missing manifest without inventing a verified release`() = runBlocking {
        val remote = Remote()
        val repo = PatchRepository(remote)
        assertEquals("v2.5.0", repo.getLatestStableRelease().getOrThrow()?.tagName)
        assertEquals("v2.5.0", repo.getLatestStableRelease(forceRefresh = true).getOrThrow()?.tagName)
        assertEquals(2, remote.manifestCalls[false])
        assertEquals(2, remote.releaseCalls)
    }
}
