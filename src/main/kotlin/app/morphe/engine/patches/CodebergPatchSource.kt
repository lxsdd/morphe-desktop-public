/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine.patches

import app.morphe.engine.model.PatchesBundle
import app.morphe.engine.model.Release
import app.morphe.engine.model.ReleaseAsset
import app.morphe.engine.network.HttpService
import app.morphe.engine.util.Logger
import io.ktor.client.request.headers
import io.ktor.http.HttpHeaders
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Public Codeberg/Forgejo release source. Its signer/cache namespace is
 * independent of GitHub and GitLab even for identical owner/repo slugs.
 */
class CodebergPatchSource(
    private val http: HttpService,
    override val repoPath: String,
) : RemotePatchSource {
    override val provider: PatchProvider = PatchProvider.CODEBERG

    private val releasesEndpoint = "https://codeberg.org/api/v1/repos/$repoPath/releases?limit=50"

    override suspend fun listReleases(): Result<List<Release>> = withContext(Dispatchers.IO) {
        try {
            Logger.info("Codeberg: fetching releases from $releasesEndpoint")
            val releases: List<Release> = http.request(releasesEndpoint) {
                headers { append(HttpHeaders.Accept, "application/json") }
            }
            Result.success(releases.filterNot { it.draft })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.warn("Codeberg releases fetch error for $repoPath: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun fetchLatestFromManifest(prerelease: Boolean): Result<Release> =
        withContext(Dispatchers.IO) {
            val branch = if (prerelease) "dev" else "main"
            val url = "https://codeberg.org/$repoPath/raw/branch/$branch/patches-bundle.json"
            try {
                val bundle: PatchesBundle = http.request(url)
                Logger.info("Codeberg: manifest found on $branch (version=${bundle.version}); asset URL is not logged")
                Result.success(bundle.toRelease(prerelease))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.info("Codeberg: no usable patches-bundle.json for $repoPath ($branch); trying releases API")
                Result.failure(e)
            }
        }

    override suspend fun downloadAsset(
        asset: ReleaseAsset,
        targetFile: File,
        onProgress: ((bytesRead: Long, contentLength: Long?) -> Unit)?,
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!isCodebergReleaseAssetUrl(asset.downloadUrl)) {
            return@withContext Result.failure(SecurityException(
                "Codeberg release asset must be served from the verified Codeberg HTTPS origin"
            ))
        }
        try {
            // PatchRepository writes to a staging file and verifies the MPP
            // signature against Codeberg's own source-specific pinned signer.
            val file = http.downloadToFile(asset.downloadUrl, targetFile, onProgress) {
                headers { append(HttpHeaders.Accept, "application/octet-stream") }
            }
            Result.success(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

/**
 * Do not turn a remote release's asset URL into an arbitrary-network download.
 * External mirrors and credentials require a separate explicitly verified route.
 */
internal fun isCodebergReleaseAssetUrl(raw: String): Boolean {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return false
    return uri.scheme.equals("https", ignoreCase = true) &&
        (uri.host.equals("codeberg.org", ignoreCase = true) ||
            uri.host.equals("www.codeberg.org", ignoreCase = true)) &&
        uri.userInfo == null && uri.port == -1 &&
        uri.rawFragment == null && !uri.rawPath.isNullOrBlank() &&
        !uri.rawPath!!.contains('\\')
}
