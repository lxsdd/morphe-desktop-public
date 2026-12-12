package app.morphe.engine.patches

import app.morphe.engine.model.Release
import app.morphe.engine.model.ReleaseAsset
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Native read-only tests: no network requests, user cache changes or signer enrollment. */
class PatchRepositoryManifestFailureCacheTest {
    private class Remote : RemotePatchSource {
        override val provider = PatchProvider.GITHUB
        override val repoPath = "read-only-test/manifest-negative-cache"
        val manifestCalls = mutableMapOf<Boolean, Int>()
        var manifestDelayMillis = 0L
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
            synchronized(manifestCalls) {
                manifestCalls[prerelease] = (manifestCalls[prerelease] ?: 0) + 1
            }
            if (manifestDelayMillis > 0) delay(manifestDelayMillis)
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

    @Test
    fun `parallel stable requests coalesce one missing manifest and release fallback`() = runBlocking {
        val remote = Remote().apply { manifestDelayMillis = 125L }
        val repo = PatchRepository(remote)
        val results = withTimeout(10_000L) {
            coroutineScope {
                (1..20).map {
                    async(Dispatchers.IO) { repo.getLatestStableRelease() }
                }.awaitAll()
            }
        }
        assertTrue(results.all { it.getOrThrow()?.tagName == "v2.5.0" })
        assertEquals(1, remote.manifestCalls[false])
        assertEquals(1, remote.releaseCalls)
    }

    @Test
    fun `stable and experimental keep independent negative manifest caches`() = runBlocking {
        val remote = Remote().apply { manifestDelayMillis = 125L }
        val repo = PatchRepository(remote)
        val results = withTimeout(10_000L) {
            coroutineScope {
                val stable = async(Dispatchers.IO) { repo.getLatestStableRelease() }
                val experimental = async(Dispatchers.IO) { repo.getLatestDevRelease() }
                stable.await() to experimental.await()
            }
        }
        assertEquals("v2.5.0", results.first.getOrThrow()?.tagName)
        assertEquals("v2.6.0-dev.7", results.second.getOrThrow()?.tagName)
        assertEquals(1, remote.manifestCalls[false])
        assertEquals(1, remote.manifestCalls[true])
        assertEquals(1, remote.releaseCalls)
    }

}
