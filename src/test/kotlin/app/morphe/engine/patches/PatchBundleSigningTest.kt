/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.patches

import app.morphe.engine.model.Release
import app.morphe.engine.model.ReleaseAsset
import app.morphe.engine.network.HttpService
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.HttpStatusCode
import app.morphe.patcher.patch.PatchBundleSignature
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class PatchBundleSigningTest {
    private val repoPath = "test-owner/test-signing-repo"
    private val tempDir: File = Files.createTempDirectory("signing-test").toFile()

    @BeforeTest
    fun setUp() {
        PatchCache.sourceDir(repoPath).deleteRecursively()
        PatchCache.sourceDir(RemotePatchSourceFactory.DEFAULT_REPO_PATH).deleteRecursively()
    }

    @AfterTest
    fun tearDown() {
        PatchCache.sourceDir(repoPath).deleteRecursively()
        PatchCache.sourceDir(RemotePatchSourceFactory.DEFAULT_REPO_PATH).deleteRecursively()
        tempDir.deleteRecursively()
    }

    private fun createBundle(name: String, content: Int, privateKey: String? = null): File {
        val file = File(tempDir, "$name.mpp")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(ByteArray(512) { content.toByte() })
            zip.closeEntry()
        }
        if (privateKey != null) {
            PatchBundleSignature.sign(file, privateKey)
        }
        return file
    }

    private class MockRemoteSource(
        override val repoPath: String,
        val files: MutableMap<String, File> = mutableMapOf()
    ) : RemotePatchSource {
        override val provider: PatchProvider = PatchProvider.GITHUB
        var releases: List<Release> = emptyList()
        var releaseError: Throwable? = null
        var downloadCount = 0
            private set
        override suspend fun listReleases(): Result<List<Release>> =
            releaseError?.let { Result.failure(it) } ?: Result.success(releases)
        override suspend fun fetchLatestFromManifest(prerelease: Boolean): Result<Release> =
            Result.failure(UnsupportedOperationException())

        override suspend fun downloadAsset(
            asset: ReleaseAsset,
            targetFile: File,
            onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?
        ): Result<File> {
            downloadCount++
            val source = files[asset.name] ?: return Result.failure(Exception("File not found: ${asset.name}"))
            targetFile.parentFile?.mkdirs()
            source.copyTo(targetFile, overwrite = true)
            return Result.success(targetFile)
        }
    }

    private fun releaseWithAsset(
        tagName: String,
        assetName: String,
        file: File,
        publicKey: String? = null,
        targetRepoPath: String = repoPath,
    ): Pair<Release, MockRemoteSource> {
        val asset = ReleaseAsset(
            name = assetName,
            downloadUrl = "https://example.com/$assetName",
            size = file.length()
        )
        val release = Release(
            tagName = tagName,
            name = tagName,
            assets = listOf(asset),
            publishedAt = "2026-10-26T10:00:00Z",
            publicKey = publicKey,
        )
        val remote = MockRemoteSource(targetRepoPath, mutableMapOf(assetName to file))
        return release to remote
    }

    @Test
    fun `cancelled PR release and manifest lookup propagate without a network request`() = runBlocking {
        val client = HttpClient(OkHttp)
        try {
            var requests = 0
            val remote = PullRequestPatchSource(HttpService(client), "test-owner", "test-repo", "1") {
                requests++
                throw CancellationException("Synthetic cancelled lookup")
            }
            assertFailsWith<CancellationException> { remote.listReleases() }
            assertFailsWith<CancellationException> { remote.fetchLatestFromManifest(false) }
            assertEquals(2, requests)
        } finally {
            client.close()
        }
    }

    @Test
    fun `unsigned bundles are accepted while no key is trusted`() = runBlocking {
        val bundle = createBundle("b1", 1)
        val (release, remote) = releaseWithAsset("v1.0.0", "patches.mpp", bundle)
        val repo = PatchRepository(remote)

        val res = repo.downloadPatches(release)
        assertTrue(res.isSuccess)
        assertNull(repo.signingKey)
    }

    @Test
    fun `first signed bundle pins its signing key`() = runBlocking {
        val bundle = createBundle("b1", 1, KEY)
        val (release, remote) = releaseWithAsset("v1.0.0", "patches.mpp", bundle)
        val repo = PatchRepository(remote)

        val res = repo.downloadPatches(release)
        assertTrue(res.isSuccess)
        assertEquals(PUBLIC_KEY, repo.signingKey)
        assertEquals("5647 5aa7 5463 474c", repo.signingKeyFingerprint)
    }

    @Test
    fun `bundle with different key is refused with PatchBundleSignerChangedException`() = runBlocking {
        val bundle1 = createBundle("b1", 1, KEY)
        val (release1, remote1) = releaseWithAsset("v1.0.0", "patches-1.mpp", bundle1)
        val repo = PatchRepository(remote1)

        val res1 = repo.downloadPatches(release1)
        assertTrue(res1.isSuccess)

        val bundle2 = createBundle("b2", 2, OTHER_KEY)
        val (release2, remote2) = releaseWithAsset("v2.0.0", "patches-2.mpp", bundle2)
        val repo2 = PatchRepository(remote2)

        val res2 = repo2.downloadPatches(release2)
        assertTrue(res2.isFailure)
        val ex = assertIs<PatchBundleSignerChangedException>(res2.exceptionOrNull())
        assertEquals(OTHER_PUBLIC_KEY, ex.signer)
        assertEquals("fe81 2c12 f3ab 4ce6", ex.signerFingerprint)
    }

    @Test
    fun `refused signer is freshly reverified before another owner prompt`() = runBlocking {
        val bundle1 = createBundle("b1", 1, KEY)
        val (release1, remote1) = releaseWithAsset("v1.0.0", "patches-1.mpp", bundle1)
        val repo = PatchRepository(remote1)
        repo.downloadPatches(release1)

        val bundle2 = createBundle("b2", 2, OTHER_KEY)
        var downloadCount = 0
        val trackingRemote = object : RemotePatchSource by remote1 {
            override suspend fun downloadAsset(
                asset: ReleaseAsset,
                targetFile: File,
                onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?
            ): Result<File> {
                downloadCount++
                targetFile.parentFile?.mkdirs()
                bundle2.copyTo(targetFile, overwrite = true)
                return Result.success(targetFile)
            }
        }
        val (release2, _) = releaseWithAsset("v2.0.0", "patches-2.mpp", bundle2)
        val repo2 = PatchRepository(trackingRemote)

        // First attempt downloads and records refusal
        val firstResult = repo2.downloadPatches(release2)
        assertTrue(firstResult.isFailure)
        assertEquals(1, downloadCount)

        // A persisted refused marker alone must not supply a trusted signer.
        // Forging its second line cannot change the actual fresh bundle signer.
        val refused = File(PatchCache.sourceDir(repoPath), "refused-release")
        val marker = refused.readLines().first()
        refused.writeText("$marker\n$PUBLIC_KEY")
        val secondResult = repo2.downloadPatches(release2)
        assertTrue(secondResult.isFailure)
        val ex = assertIs<PatchBundleSignerChangedException>(secondResult.exceptionOrNull())
        assertEquals(OTHER_PUBLIC_KEY, ex.signer)
        assertEquals(2, downloadCount, "A new trusted signer prompt requires new online evidence")
        assertEquals(PUBLIC_KEY, repo2.readSigningKey(), "Local signer pin remains unchanged")
    }

    @Test
    fun `trusting new key allows installing release of that key`() = runBlocking {
        val bundle1 = createBundle("b1", 1, KEY)
        val (release1, remote1) = releaseWithAsset("v1.0.0", "patches-1.mpp", bundle1)
        val repo = PatchRepository(remote1)
        repo.downloadPatches(release1)

        val bundle2 = createBundle("b2", 2, OTHER_KEY)
        val (release2, remote2) = releaseWithAsset("v2.0.0", "patches-2.mpp", bundle2)
        val repo2 = PatchRepository(remote2)

        val failed = repo2.downloadPatches(release2)
        assertTrue(failed.isFailure)

        // Trust the new key
        repo2.trustSigningKey(OTHER_PUBLIC_KEY)
        assertEquals(OTHER_PUBLIC_KEY, repo2.signingKey)

        // Retry download
        val retry = repo2.downloadPatches(release2)
        assertTrue(retry.isSuccess)
    }

    @Test
    fun `tampered bundle throws SecurityException`() {
        runBlocking {
            val bundle = createBundle("tampered", 1, KEY)
            val bytes = bundle.readBytes()
            bytes[50] = (bytes[50].toInt() xor 0xFF).toByte()
            bundle.writeBytes(bytes)

            val (release, remote) = releaseWithAsset("v1.0.0", "tampered.mpp", bundle)
            val repo = PatchRepository(remote)

            val res = repo.downloadPatches(release)
            assertTrue(res.isFailure)
            assertIs<SecurityException>(res.exceptionOrNull())
        }
    }

    @Test
    fun `cached unsigned bundle fails as integrity error without signer review`() = runBlocking {
        // First bundle is signed and pins KEY
        val bundle1 = createBundle("b1", 1, KEY)
        val (release1, remote1) = releaseWithAsset("v1.0.0", "patches-1.mpp", bundle1)
        val repo = PatchRepository(remote1)
        repo.downloadPatches(release1)
        assertEquals(PUBLIC_KEY, repo.signingKey)

        // Second bundle is an unsigned bundle (like an older release) that was already cached on disk
        val bundle2 = createBundle("b2", 2) // unsigned
        val (release2, remote2) = releaseWithAsset("v2.0.0", "patches-2.mpp", bundle2)
        val asset2 = release2.assets.first()
        val cachedTarget = PatchCache.cachedFile(repoPath, release2, asset2)
        cachedTarget.parentFile?.mkdirs()
        bundle2.copyTo(cachedTarget, overwrite = true)
        assertTrue(PatchCache.getCachedFile(repoPath, release2) != null, "Cached file must exist in cache")

        val repo2 = PatchRepository(remote2)
        val res = repo2.downloadPatches(release2)
        assertTrue(res.isFailure, "Cached unsigned bundle must not be trusted when a key is pinned")
        assertIs<SecurityException>(res.exceptionOrNull())
        assertFalse(res.exceptionOrNull() is PatchBundleSignerChangedException)
        assertTrue(cachedTarget.isFile, "Untrusted cached bytes must not be deleted")
        assertEquals(PUBLIC_KEY, repo2.readSigningKey(), "Existing trust pin must remain unchanged")
        assertFalse(File(PatchCache.sourceDir(repoPath), "refused-release").exists())
    }

    @Test
    fun `official patches repo falls back to official signing key when unpinned`() {
        val remote = MockRemoteSource(RemotePatchSourceFactory.DEFAULT_REPO_PATH)
        val repo = PatchRepository(remote)

        assertEquals(RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY, repo.signingKey)
        assertEquals("9d49 663c 29c8 9930", repo.signingKeyFingerprint)
    }

    @Test
    fun `GitLab lookalike path does not inherit official GitHub signing key`() {
        val officialPath = RemotePatchSourceFactory.DEFAULT_REPO_PATH
        val gitlab = object : RemotePatchSource by MockRemoteSource(officialPath) {
            override val provider: PatchProvider = PatchProvider.GITLAB
        }
        val real = PatchRepository(MockRemoteSource(officialPath))
        val other = PatchRepository(gitlab)
        assertEquals(RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY, real.officialSigningKey)
        assertNull(other.officialSigningKey)
        assertNotEquals(real.cacheKey, other.cacheKey)
    }

    @Test
    fun `GitLab legacy pin prompts only for the actual verified signer of a fresh bundle`() = runBlocking {
        val signed = createBundle("isolated-gitlab", 3, KEY)
        val (release, githubRemote) = releaseWithAsset(
            "v1.0.0", "patches-gitlab.mpp", signed,
        )
        var downloads = 0
        val gitlabRemote = object : RemotePatchSource by githubRemote {
            override val provider = PatchProvider.GITLAB
            override suspend fun downloadAsset(
                asset: ReleaseAsset,
                targetFile: File,
                onProgress: ((Long, Long?) -> Unit)?,
            ): Result<File> {
                downloads++
                return githubRemote.downloadAsset(asset, targetFile, onProgress)
            }
        }
        val repo = PatchRepository(gitlabRemote)
        val legacyKey = File(PatchCache.sourceDir(repoPath), "signing.key")
            .apply { writeText(OTHER_PUBLIC_KEY) }
        val scopedCache = PatchCache.sourceDir(repo.cacheKey)
        try {
            val blocked = repo.downloadPatches(release)
            assertTrue(blocked.isFailure)
            val actual = assertIs<PatchBundleSignerChangedException>(blocked.exceptionOrNull())
            assertEquals(PUBLIC_KEY, actual.signer)
            assertEquals(1, downloads, "Only an isolated review download is allowed")
            assertEquals(OTHER_PUBLIC_KEY, legacyKey.readText())
            assertFalse(scopedCache.resolve("signing.key").exists())
            assertFalse(PatchCache.cachedFile(repo.cacheKey, release, release.assets.first()).exists())
            assertFalse(scopedCache.listFiles().orEmpty().any { it.name.startsWith(".morphe-signer-review-") })

            // Approval is explicit and scoped; no old shared signing decision
            // was copied or erased by the signer-only inspection.
            repo.trustSigningKey(actual.signer)
            val allowed = repo.downloadPatches(release)
            assertTrue(allowed.isSuccess)
            assertEquals(2, downloads)
            assertEquals(PUBLIC_KEY, repo.signingKey)
            assertEquals(OTHER_PUBLIC_KEY, legacyKey.readText())
        } finally {
            scopedCache.deleteRecursively()
        }
    }

    @Test
    fun `ambiguous legacy trust cannot be dismissed by an unsigned probe`() = runBlocking {
        val unsigned = createBundle("unsigned-gitlab-probe", 4)
        val (release, githubRemote) = releaseWithAsset(
            "v1.0.0", "unsigned-gitlab.mpp", unsigned,
        )
        val gitlabRemote = object : RemotePatchSource by githubRemote {
            override val provider = PatchProvider.GITLAB
        }
        val repo = PatchRepository(gitlabRemote)
        val legacyKey = File(PatchCache.sourceDir(repoPath), "signing.key")
            .apply { writeText(OTHER_PUBLIC_KEY) }
        val scopedCache = PatchCache.sourceDir(repo.cacheKey)
        try {
            val result = repo.downloadPatches(release)
            assertTrue(result.isFailure)
            assertFalse(result.exceptionOrNull() is PatchBundleSignerChangedException)
            assertTrue(result.exceptionOrNull() is SecurityException)
            assertEquals(OTHER_PUBLIC_KEY, legacyKey.readText())
            assertFalse(scopedCache.resolve("signing.key").exists())
            assertFalse(scopedCache.listFiles().orEmpty().any { it.name.startsWith(".morphe-signer-review-") })
        } finally {
            scopedCache.deleteRecursively()
        }
    }

    @Test
    fun `ambiguous signer trust refuses offline cached bundles with no online release`() = runBlocking {
        val source = object : RemotePatchSource {
            override val provider = PatchProvider.GITLAB
            override val repoPath = this@PatchBundleSigningTest.repoPath
            override suspend fun listReleases(): Result<List<Release>> =
                Result.failure(IllegalStateException("synthetic offline"))
            override suspend fun fetchLatestFromManifest(prerelease: Boolean): Result<Release> =
                Result.failure(IllegalStateException("synthetic offline"))
            override suspend fun downloadAsset(
                asset: ReleaseAsset,
                targetFile: File,
                onProgress: ((Long, Long?) -> Unit)?,
            ): Result<File> = Result.failure(IllegalStateException("offline: no download"))
        }
        val repo = PatchRepository(source)
        val legacyKey = File(PatchCache.sourceDir(repoPath), "signing.key")
            .apply { writeText(OTHER_PUBLIC_KEY) }
        val scopedCache = PatchCache.sourceDir(repo.cacheKey)
        try {
            scopedCache.resolve("v1.0.0__unverified.mpp").writeText("do not load")
            val result = PatchResolver.resolveRemote(repo, usePreRelease = false)
            assertNull(result.patchFile)
            assertIs<PatchResolver.Error.LegacyTrustReviewRequired>(result.error)
            assertEquals(OTHER_PUBLIC_KEY, legacyKey.readText())
        } finally {
            scopedCache.deleteRecursively()
        }
    }

    @Test
    fun `signed previously enrolled bundle remains usable with verified offline fallback`() = runBlocking {
        val signed = createBundle("verified-offline", 4, KEY)
        val (release, remote) = releaseWithAsset("v8.1.0", "verified-offline.mpp", signed)
        val repo = PatchRepository(remote)
        val online = repo.downloadPatches(release).getOrThrow()
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertEquals(online, repo.verifyCachedBundleForOffline(online).getOrThrow())
        assertEquals(online, repo.getVerifiedCachedFile(release))
        val resolved = PatchResolver.resolveRemote(repo, usePreRelease = false)
        assertTrue(resolved.isOffline)
        assertEquals(online, resolved.patchFile)
    }

    @Test
    fun `offline tampered signed bundle fails closed without altering signer pin`() = runBlocking {
        val original = createBundle("original-offline", 5, KEY)
        val tampered = createBundle("different-signer-offline", 6, OTHER_KEY)
        val (release, remote) = releaseWithAsset("v8.2.0", "offline-tampered.mpp", original)
        val repo = PatchRepository(remote)
        val cached = repo.downloadPatches(release).getOrThrow()
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        tampered.copyTo(cached, overwrite = true)
        val verification = repo.verifyCachedBundleForOffline(cached)
        assertTrue(verification.isFailure)
        assertIs<SecurityException>(verification.exceptionOrNull())
        assertFalse(verification.exceptionOrNull() is PatchBundleSignerChangedException)
        assertNull(repo.getVerifiedCachedFile(release))
        val resolved = PatchResolver.resolveRemote(repo, usePreRelease = false)
        assertNull(resolved.patchFile)
        assertIs<PatchResolver.Error.OfflineCacheUnverified>(resolved.error)
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertTrue(cached.exists(), "A failed verification must not delete user cache data")
    }

    @Test
    fun `unsigned online bundle does not gain unchecked offline trust`() = runBlocking {
        val unsigned = createBundle("unsigned-offline", 7)
        val (release, remote) = releaseWithAsset("v8.3.0", "unsigned-offline.mpp", unsigned)
        val repo = PatchRepository(remote)
        val cached = repo.downloadPatches(release).getOrThrow()
        assertNull(repo.readSigningKey())
        assertTrue(repo.verifyCachedBundleForOffline(cached).isFailure)
        assertNull(repo.getVerifiedCachedFile(release))
        val result = PatchResolver.resolveRemote(repo, usePreRelease = false)
        assertNull(result.patchFile)
        assertTrue(assertIs<PatchResolver.Error.OfflineCacheUnverified>(result.error).missingSigningKey)
        val pinned = PatchResolver.resolveRemote(repo, usePreRelease = false, pinnedTag = release.tagName, strictPin = true)
        assertNull(pinned.patchFile)
        assertTrue(assertIs<PatchResolver.Error.OfflineCacheUnverified>(pinned.error).missingSigningKey)
        assertTrue(cached.exists())
    }

    @Test
    fun `403 and 404 release errors preserve missing signer rejection for automatic and pinned sources`() = runBlocking {
        val old = createBundle("unavailable-unsigned-cache", 41)
        val (release, remote) = releaseWithAsset("v8.3.5", "unavailable.mpp", old)
        val cached = PatchRepository(remote).downloadPatches(release).getOrThrow()
        for (status in listOf(HttpStatusCode.Forbidden, HttpStatusCode.NotFound)) {
            remote.releaseError = HttpService.HttpException(status)
            val repo = PatchRepository(remote)
            for (pinnedTag in listOf(null, release.tagName)) {
                val result = PatchResolver.resolveRemote(
                    repo, usePreRelease = false, pinnedTag = pinnedTag,
                    strictPin = pinnedTag != null, forceRefresh = true,
                )
                assertNull(result.patchFile)
                val error = assertIs<PatchResolver.Error.OfflineCacheUnverified>(result.error)
                assertTrue(error.missingSigningKey)
                assertEquals(status.value, error.sourceHttpStatus)
                assertNull(repo.readSigningKey())
                assertContentEquals(old.readBytes(), cached.readBytes())
            }
        }
        assertEquals(1, remote.downloadCount)
    }

    @Test
    fun `unavailable source without cache reports actual access status even with strict pin`() = runBlocking {
        val remote = MockRemoteSource(repoPath)
        for (status in listOf(HttpStatusCode.Forbidden, HttpStatusCode.NotFound)) {
            remote.releaseError = HttpService.HttpException(status)
            val repo = PatchRepository(remote)
            for (pinnedTag in listOf(null, "v8.3.5")) {
                val result = PatchResolver.resolveRemote(
                    repo, usePreRelease = false, pinnedTag = pinnedTag,
                    strictPin = pinnedTag != null, forceRefresh = true,
                )
                assertNull(result.patchFile)
                assertEquals(status.value, assertIs<PatchResolver.Error.ReleaseFetchFailed>(result.error).sourceHttpStatus)
            }
        }
        assertEquals(0, remote.downloadCount)
    }

    @Test
    fun `transient failure does not masquerade as unavailable repository`() = runBlocking {
        val remote = MockRemoteSource(repoPath)
        for (status in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.ServiceUnavailable)) {
            remote.releaseError = HttpService.HttpException(status)
            val result = PatchResolver.resolveRemote(PatchRepository(remote), usePreRelease = false, forceRefresh = true)
            assertNull(result.patchFile)
            assertNull(assertIs<PatchResolver.Error.ReleaseFetchFailed>(result.error).sourceHttpStatus)
        }
    }

    @Test
    fun `access errors retain verified offline fallback and existing signer pin`() = runBlocking {
        val signed = createBundle("unavailable-signed-cache", 42, KEY)
        val (release, remote) = releaseWithAsset("v8.3.6", "signed-fallback.mpp", signed)
        val cached = PatchRepository(remote).downloadPatches(release).getOrThrow()
        for (status in listOf(HttpStatusCode.Forbidden, HttpStatusCode.NotFound)) {
            remote.releaseError = HttpService.HttpException(status)
            val repo = PatchRepository(remote)
            val result = PatchResolver.resolveRemote(repo, usePreRelease = false, forceRefresh = true)
            assertEquals(cached, result.patchFile)
            assertTrue(result.isOffline)
            assertNull(result.error)
            assertEquals(PUBLIC_KEY, repo.readSigningKey())
        }
        assertEquals(1, remote.downloadCount)
    }

    @Test
    fun `unpinned community cache recovers via fresh online resolution but never becomes offline trust`() = runBlocking {
        val old = createBundle("old-unsigned-cache", 31)
        val fresh = createBundle("fresh-unsigned-remote", 32)
        val (release, remote) = releaseWithAsset("v8.3.1", "community-refresh.mpp", old)
        val cached = PatchRepository(remote).downloadPatches(release).getOrThrow()
        remote.files[release.assets.single().name] = fresh
        remote.releases = listOf(release)
        val reopened = PatchRepository(remote)
        assertEquals(cached, PatchCache.getCachedFile(reopened.cacheKey, release))
        val resolved = PatchResolver.resolveRemote(reopened, usePreRelease = false)
        assertEquals(cached, resolved.patchFile)
        assertFalse(resolved.isOffline)
        assertEquals(2, remote.downloadCount)
        assertContentEquals(fresh.readBytes(), cached.readBytes())
        assertNull(reopened.readSigningKey())
        assertTrue(reopened.verifyCachedBundleForOffline(cached).isFailure)
        assertNull(reopened.getVerifiedCachedFile(release))
    }

    @Test
    fun `unpinned cache can enroll only the actual freshly downloaded signer`() = runBlocking {
        val old = createBundle("untrusted-old-signer", 33, OTHER_KEY)
        val fresh = createBundle("fresh-declared-signer", 34, KEY)
        val (published, remote) = releaseWithAsset("v8.3.2", "fresh-signer.mpp", fresh, publicKey = PUBLIC_KEY)
        val release = published.copy(assets = published.assets.map { it.copy(size = 0L) })
        val repo = PatchRepository(remote)
        val cached = PatchCache.cachedFile(repo.cacheKey, release, release.assets.single())
        old.copyTo(cached, overwrite = true)
        assertEquals(cached, PatchCache.getCachedFile(repo.cacheKey, release))
        assertNull(repo.readSigningKey())
        assertTrue(repo.verifyCachedBundleForOffline(cached).isFailure)
        assertEquals(cached, repo.downloadPatches(release).getOrThrow())
        assertEquals(1, remote.downloadCount)
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertContentEquals(fresh.readBytes(), cached.readBytes())
        assertEquals(cached, repo.verifyCachedBundleForOffline(cached).getOrThrow())
    }

    @Test
    fun `failed remote recovery preserves unverified cache and never supplies a patch file`() = runBlocking {
        val old = createBundle("unverified-recovery-failure", 35)
        val (release, remote) = releaseWithAsset("v8.3.3", "unverified-recovery.mpp", old)
        val cached = PatchRepository(remote).downloadPatches(release).getOrThrow()
        remote.files.clear()
        remote.releases = listOf(release)
        val reopened = PatchRepository(remote)
        assertEquals(cached, PatchCache.getCachedFile(reopened.cacheKey, release))
        val result = PatchResolver.resolveRemote(reopened, usePreRelease = false)
        assertNull(result.patchFile)
        assertIs<PatchResolver.Error.DownloadFailed>(result.error)
        assertEquals(2, remote.downloadCount)
        assertNull(reopened.readSigningKey())
        assertContentEquals(old.readBytes(), cached.readBytes())
        assertNull(reopened.getVerifiedCachedFile(release))
    }

    @Test
    fun `unpinned cache recovery still enforces a published signing key`() = runBlocking {
        val old = createBundle("old-cache-declared-key", 36)
        val freshWrong = createBundle("fresh-wrong-key", 37, OTHER_KEY)
        val (published, remote) = releaseWithAsset("v8.3.4", "declared-key-recovery.mpp", freshWrong, publicKey = PUBLIC_KEY)
        val release = published.copy(assets = published.assets.map { it.copy(size = 0L) })
        val repo = PatchRepository(remote)
        val cached = PatchCache.cachedFile(repo.cacheKey, release, release.assets.single())
        old.copyTo(cached, overwrite = true)
        assertEquals(cached, PatchCache.getCachedFile(repo.cacheKey, release))
        val result = repo.downloadPatches(release)
        assertEquals(OTHER_PUBLIC_KEY, assertIs<PatchBundleSignerChangedException>(result.exceptionOrNull()).signer)
        assertEquals(1, remote.downloadCount)
        assertNull(repo.readSigningKey())
        assertContentEquals(old.readBytes(), cached.readBytes())
        assertTrue(repo.verifyCachedBundleForOffline(cached).isFailure)
    }

    @Test
    fun `offline verifier cannot be tricked into reading a sibling source bundle`() = runBlocking {
        val signed = createBundle("outside-root", 8, KEY)
        val (release, remote) = releaseWithAsset("v8.4.0", "outside-root.mpp", signed)
        val repo = PatchRepository(remote)
        repo.downloadPatches(release).getOrThrow()
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertTrue(repo.verifyCachedBundleForOffline(signed).isFailure)
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
    }

    @Test
    fun `official patches repo refuses unsigned bundles on first download`() = runBlocking {
        val bundle = createBundle("unsigned", 1)
        val (release, remote) = releaseWithAsset(
            tagName = "v1.0.0",
            assetName = "patches.mpp",
            file = bundle,
            targetRepoPath = RemotePatchSourceFactory.DEFAULT_REPO_PATH,
        )
        val repo = PatchRepository(remote)

        val res = repo.downloadPatches(release)
        assertTrue(res.isFailure)
        val ex = assertIs<PatchBundleSignerChangedException>(res.exceptionOrNull())
        assertNull(ex.signer)
    }

    @Test
    fun `release declaring published key enforces key on unpinned repo`() = runBlocking {
        val bundleOther = createBundle("other", 1, OTHER_KEY)
        val (releaseOther, remoteOther) = releaseWithAsset(
            tagName = "v1.0.0",
            assetName = "patches-other.mpp",
            file = bundleOther,
            publicKey = PUBLIC_KEY,
        )
        val repoOther = PatchRepository(remoteOther)

        val resOther = repoOther.downloadPatches(releaseOther)
        assertTrue(resOther.isFailure)
        val ex = assertIs<PatchBundleSignerChangedException>(resOther.exceptionOrNull())
        assertEquals(OTHER_PUBLIC_KEY, ex.signer)

        // Same source with bundle matching the declared public key
        val bundleExpected = createBundle("expected", 2, KEY)
        val (releaseExpected, remoteExpected) = releaseWithAsset(
            tagName = "v1.0.1",
            assetName = "patches-expected.mpp",
            file = bundleExpected,
            publicKey = PUBLIC_KEY,
        )
        val repoExpected = PatchRepository(remoteExpected)

        val resExpected = repoExpected.downloadPatches(releaseExpected)
        assertTrue(resExpected.isSuccess)
        assertEquals(PUBLIC_KEY, repoExpected.signingKey)
    }


    @Test
    fun `valid signed cache is reused without a second online download`() = runBlocking {
        val bundle = createBundle("signed-cache-reuse", 20, KEY)
        val (release, remote) = releaseWithAsset("v8.4.0", "signed-cache-reuse.mpp", bundle)
        val repo = PatchRepository(remote)
        val original = repo.downloadPatches(release).getOrThrow()
        remote.files.clear()
        assertEquals(original, repo.downloadPatches(release).getOrThrow())
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
    }

    @Test
    fun `locally swapped cached signer never generates a trust prompt`() = runBlocking {
        val original = createBundle("cache-original", 21, KEY)
        val swapped = createBundle("cache-other-signer", 22, OTHER_KEY)
        val (release, remote) = releaseWithAsset("v8.5.0", "cache-signer-swap.mpp", original)
        val repo = PatchRepository(remote)
        val cached = repo.downloadPatches(release).getOrThrow()
        swapped.copyTo(cached, overwrite = true)
        remote.files.clear()
        val result = repo.downloadPatches(release)
        assertTrue(result.isFailure)
        assertIs<SecurityException>(result.exceptionOrNull())
        assertFalse(result.exceptionOrNull() is PatchBundleSignerChangedException)
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertTrue(cached.isFile)
        assertFalse(File(PatchCache.sourceDir(repoPath), "refused-release").exists())
    }

    @Test
    fun `malformed release path never triggers remote download`() = runBlocking {
        var downloads = 0
        val remote = object : RemotePatchSource by MockRemoteSource(repoPath) {
            override suspend fun downloadAsset(
                asset: ReleaseAsset, targetFile: File,
                onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?
            ): Result<File> {
                downloads++
                return Result.success(targetFile)
            }
        }
        val repo = PatchRepository(remote)
        for (name in listOf("../escape.mpp", "..\\escape.mpp", "C:\\outside.mpp", "bad?.mpp")) {
            val release = Release(
                tagName = "v8.6.0",
                assets = listOf(ReleaseAsset(name = name, downloadUrl = "https://example.com/asset"))
            )
            assertIs<SecurityException>(repo.downloadPatches(release).exceptionOrNull())
        }
        assertEquals(0, downloads)
        assertNull(repo.readSigningKey())
    }


    @Test
    fun `normal online download stages and publishes only fully verified bundles`() = runBlocking {
        val verified = createBundle("staged-valid", 24, KEY)
        val (release, remote) = releaseWithAsset("v8.7.0", "staged-valid.mpp", verified)
        val target = PatchCache.cachedFile(repoPath, release, release.assets.first())
        val repo = PatchRepository(remote)
        val output = repo.downloadPatches(release).getOrThrow()
        assertEquals(target.canonicalFile, output.canonicalFile)
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertEquals(PUBLIC_KEY, PatchBundleSignature.verify(target))
        assertFalse(PatchCache.sourceDir(repoPath).listFiles().orEmpty().any {
            it.name.startsWith(".morphe-bundle-")
        })
    }

    @Test
    fun `a partial failed download never publishes a cache bundle`() = runBlocking {
        val asset = ReleaseAsset(name = "partial.mpp", downloadUrl = "https://example.com/partial")
        val release = Release(tagName = "v8.8.0", assets = listOf(asset))
        val remote = object : RemotePatchSource by MockRemoteSource(repoPath) {
            override suspend fun downloadAsset(
                asset: ReleaseAsset, targetFile: File,
                onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?
            ): Result<File> {
                targetFile.writeText("partial bytes; not an MPP")
                return Result.failure(IllegalStateException("interrupted stream"))
            }
        }
        val repo = PatchRepository(remote)
        assertTrue(repo.downloadPatches(release).isFailure)
        assertFalse(PatchCache.cachedFile(repoPath, release, asset).exists())
        assertNull(repo.readSigningKey())
        assertFalse(PatchCache.sourceDir(repoPath).listFiles().orEmpty().any {
            it.name.startsWith(".morphe-bundle-")
        })
    }

    @Test
    fun `untrusted signer is never published or enrolled by the staging path`() = runBlocking {
        val enrolled = createBundle("first-staged", 25, KEY)
        val unexpected = createBundle("unexpected-staged", 26, OTHER_KEY)
        val (firstRelease, firstRemote) = releaseWithAsset("v8.9.0", "first-staged.mpp", enrolled)
        val repo = PatchRepository(firstRemote)
        repo.downloadPatches(firstRelease).getOrThrow()
        val (secondRelease, secondRemote) = releaseWithAsset("v8.9.1", "unexpected-staged.mpp", unexpected)
        val result = PatchRepository(secondRemote).downloadPatches(secondRelease)
        assertIs<PatchBundleSignerChangedException>(result.exceptionOrNull())
        assertFalse(PatchCache.cachedFile(repoPath, secondRelease, secondRelease.assets.first()).exists())
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertFalse(PatchCache.sourceDir(repoPath).listFiles().orEmpty().any {
            it.name.startsWith(".morphe-bundle-")
        })
    }

    @Test
    fun `offline refused release cannot claim a signer from local marker`() = runBlocking {
        val original = createBundle("marker-original", 27, KEY)
        val unexpected = createBundle("marker-other", 28, OTHER_KEY)
        val (first, remoteFirst) = releaseWithAsset("v8.10.0", "marker-first.mpp", original)
        PatchRepository(remoteFirst).downloadPatches(first).getOrThrow()
        val (second, remoteSecond) = releaseWithAsset("v8.10.1", "marker-second.mpp", unexpected)
        val repo = PatchRepository(remoteSecond)
        assertIs<PatchBundleSignerChangedException>(repo.downloadPatches(second).exceptionOrNull())
        val refusal = File(PatchCache.sourceDir(repoPath), "refused-release")
        val marker = refusal.readLines().first()
        refusal.writeText("$marker\n$OTHER_PUBLIC_KEY")
        remoteSecond.files.clear()
        val result = repo.downloadPatches(second)
        assertTrue(result.isFailure)
        assertFalse(result.exceptionOrNull() is PatchBundleSignerChangedException)
        assertEquals(PUBLIC_KEY, repo.readSigningKey())
        assertTrue(refusal.exists())
    }


    @Test
    fun `a signer pin changed during transfer cannot authorize a newly downloaded bundle`() = runBlocking {
        val originallyTrusted = createBundle("race-original", 30, KEY)
        val changedSigner = createBundle("race-new", 31, OTHER_KEY)
        val (originalRelease, originalRemote) =
            releaseWithAsset("v8.11.0", "race-original.mpp", originallyTrusted)
        val repo = PatchRepository(originalRemote)
        repo.downloadPatches(originalRelease).getOrThrow()
        assertEquals(PUBLIC_KEY, repo.readSigningKey())

        val asset = ReleaseAsset(
            name = "race-new.mpp",
            downloadUrl = "https://example.com/race-new",
            size = changedSigner.length(),
        )
        val release = Release(tagName = "v8.11.1", assets = listOf(asset))
        val remote = object : RemotePatchSource by MockRemoteSource(repoPath) {
            override suspend fun downloadAsset(
                asset: ReleaseAsset,
                targetFile: File,
                onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?
            ): Result<File> {
                changedSigner.copyTo(targetFile, overwrite = true)
                // Model another writer changing the persisted owner approval
                // while network I/O is still active.
                File(PatchCache.sourceDir(repoPath), "signing.key").writeText(OTHER_PUBLIC_KEY)
                return Result.success(targetFile)
            }
        }
        val result = PatchRepository(remote).downloadPatches(release)
        assertIs<SecurityException>(result.exceptionOrNull())
        assertFalse(result.exceptionOrNull() is PatchBundleSignerChangedException)
        assertFalse(PatchCache.cachedFile(repoPath, release, asset).exists(),
            "No downloaded bundle may be published under changed signer trust")
        assertEquals(OTHER_PUBLIC_KEY, repo.readSigningKey(),
            "Never silently rewrite another actor's changed signer pin")
        assertFalse(PatchCache.sourceDir(repoPath).listFiles().orEmpty().any {
            it.name.startsWith(".morphe-bundle-")
        })
    }

    companion object {
        const val KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
        const val PUBLIC_KEY = "A6EHv/POEL4dcN0Y50vAmWfk1jCbpQ1fHdyGZBJVMbg="
        const val OTHER_KEY = "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc="
        const val OTHER_PUBLIC_KEY = "6kpsY+KcUgq+9VB7Ey7F+ZVHdq6+vnuSQh7qaRRG0iw="
    }
}
