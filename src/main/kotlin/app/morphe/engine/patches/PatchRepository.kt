/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.patches

import app.morphe.engine.model.Release
import app.morphe.engine.util.Logger
import app.morphe.patcher.patch.PatchBundleSignature
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Caching repository wrapping a [RemotePatchSource] with in-memory TTL, manifest lookup, and on-disk caching. */
class PatchRepository(
    val remoteSource: RemotePatchSource,
) {
    val repoPath: String get() = remoteSource.repoPath
    /** Cache/trust namespace, distinct for GitLab and each GitHub PR. */
    val cacheKey: String get() = PatchCache.cacheKey(remoteSource)
    private val isOfficialGitHub: Boolean get() =
        remoteSource.provider == PatchProvider.GITHUB &&
            repoPath.equals(RemotePatchSourceFactory.DEFAULT_REPO_PATH, ignoreCase = true)

    /** Key official Morphe Patches releases are signed with when [repoPath] is the default source. */
    val officialSigningKey: String?
        get() = if (isOfficialGitHub) {
            RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY
        } else null

    /** Trusted signing key pinned for this source, or the official key if default source, or null. */
    val signingKey: String? get() = readSigningKey() ?: officialSigningKey

    /** [signingKey] in the short fingerprint form, see [PatchBundleSignature.fingerprint]. */
    val signingKeyFingerprint: String? get() = signingKey?.let(PatchBundleSignature::fingerprint)

    companion object {
        private const val CACHE_TTL_MS = 5 * 60 * 1000L // 5 minutes
        private const val FAILURE_TTL_MS = 10 * 1000L // 10 seconds to coalesce concurrent callers on failure
        private const val MANIFEST_FAILURE_TTL_MS = 5 * 60 * 1000L
        private const val SIGNING_KEY_FILE = "signing.key"
        private const val REFUSED_RELEASE_FILE = "refused-release"
    }

    private val fetchMutex = Mutex()

    private var cachedReleases: List<Release>? = null
    private var lastFailureResult: Result<List<Release>>? = null
    private var cacheTimestamp: Long = 0L
    private var lastCacheHitLogTimestamp: Long = 0L

    // Failures and successful manifests are channel-specific, so an absent
    // stable metadata file does not disable experimental source discovery.
    private val cachedManifests = ConcurrentHashMap<Boolean, Pair<Long, Release>>()
    private val failedManifests = ConcurrentHashMap<Boolean, Long>()

    // Single-flight per release channel: parallel requests must not stampede
    // a failing CDN manifest, while stable and prerelease remain independent.
    private val manifestMutexes = mapOf(false to Mutex(), true to Mutex())

    /** Fetches releases, returning cached results unless expired or [forceRefresh] is true. */
    suspend fun fetchReleases(forceRefresh: Boolean = false): Result<List<Release>> =
        withContext(Dispatchers.IO) {
            fetchMutex.withLock {
                val cached = cachedReleases
                val now = System.currentTimeMillis()
                if (!forceRefresh && cached != null &&
                    (now - cacheTimestamp) < CACHE_TTL_MS
                ) {
                    val age = (now - cacheTimestamp) / 1000
                    if (now - lastCacheHitLogTimestamp >= 2000L) {
                        lastCacheHitLogTimestamp = now
                        Logger.info("Using cached releases from $repoPath (${cached.size} releases, age=${age}s)")
                    }
                    return@withContext Result.success(cached)
                }

                // Reuse recent failure to coalesce concurrent requests.
                if (!forceRefresh && lastFailureResult != null &&
                    (now - cacheTimestamp) < FAILURE_TTL_MS
                ) {
                    val stale = cachedReleases
                    if (stale != null) {
                        return@withContext Result.success(stale)
                    }
                    return@withContext lastFailureResult!!
                }

                val result = remoteSource.listReleases()
                cacheTimestamp = System.currentTimeMillis()
                lastCacheHitLogTimestamp = cacheTimestamp
                result.onSuccess { fresh ->
                    cachedReleases = fresh
                    lastFailureResult = null
                }
                // Fall back to stale cache on network failure.
                if (result.isFailure) {
                    lastFailureResult = result
                    val stale = cachedReleases
                    if (stale != null) {
                        Logger.info("Returning stale cached releases from $repoPath after fetch failure")
                        return@withContext Result.success(stale)
                    }
                }
                result
            }
        }

    /**
     * Explicit online release audit, separate from choosing a trusted bundle.
     * Never return stale releases as if the current remote catalog were verified.
     * A successful response also refreshes the versions browser's 5-minute cache.
     */
    suspend fun auditPublishedReleases(): Result<List<Release>> = withContext(Dispatchers.IO) {
        val online = remoteSource.listReleases()
        val fresh = online.getOrNull()
        if (fresh != null) {
            fetchMutex.withLock {
                cachedReleases = fresh
                lastFailureResult = null
                cacheTimestamp = System.currentTimeMillis()
                lastCacheHitLogTimestamp = cacheTimestamp
            }
        }
        online
    }

    /** Stable releases only (non-prerelease). */
    suspend fun fetchStableReleases(forceRefresh: Boolean = false): Result<List<Release>> =
        fetchReleases(forceRefresh = forceRefresh).map { releases -> releases.filter { it.isUsablePublishedBundleRelease() && !it.isDevRelease() } }

    /** Dev / prerelease versions only. */
    suspend fun fetchDevReleases(forceRefresh: Boolean = false): Result<List<Release>> =
        fetchReleases(forceRefresh = forceRefresh).map { releases -> releases.filter { it.isUsablePublishedBundleRelease() && it.isDevRelease() } }

    suspend fun getLatestStableRelease(forceRefresh: Boolean = false): Result<Release?> =
        latestFromManifestOrApi(prerelease = false, forceRefresh = forceRefresh)

    suspend fun getLatestDevRelease(forceRefresh: Boolean = false): Result<Release?> =
        latestFromManifestOrApi(prerelease = true, forceRefresh = forceRefresh)

    /** Resolves latest release via manifest CDN, falling back to releases API. */
    private suspend fun latestFromManifestOrApi(
        prerelease: Boolean,
        forceRefresh: Boolean = false,
    ): Result<Release?> =
        withContext(Dispatchers.IO) {
            val manifest = manifestMutexes.getValue(prerelease).withLock {
                val now = System.currentTimeMillis()
                val cached = cachedManifests[prerelease]?.takeIf {
                    !forceRefresh && now - it.first < CACHE_TTL_MS
                }?.second
                val skipFailedManifest = !forceRefresh &&
                    failedManifests[prerelease]?.let { now - it < MANIFEST_FAILURE_TTL_MS } == true
                when {
                    cached != null -> cached
                    skipFailedManifest -> {
                        Logger.info("Skipping recently failed patches-bundle.json for $repoPath; using releases API")
                        null
                    }
                    else -> remoteSource.fetchLatestFromManifest(prerelease).fold(
                        onSuccess = { release ->
                            cachedManifests[prerelease] = System.currentTimeMillis() to release
                            failedManifests.remove(prerelease)
                            release
                        },
                        onFailure = {
                            // This is a cache hint, not a verified freshness result.
                            // Explicit refresh always retries the actual endpoint.
                            failedManifests[prerelease] = System.currentTimeMillis()
                            null
                        },
                    )
                }
            }
            manifest?.let {
                Logger.info("Latest ${if (prerelease) "dev" else "stable"} via patches-bundle.json: ${it.tagName}")
                val release = if (isOfficialGitHub) {
                    it.copy(publicKey = it.publicKey ?: RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY)
                } else it
                return@withContext Result.success(release)
            }
            if (prerelease) fetchDevReleases(forceRefresh = forceRefresh).map { list ->
                fallbackPublishedBundleRelease(list, prerelease)?.let {
                    if (isOfficialGitHub) {
                        it.copy(publicKey = it.publicKey ?: RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY)
                    } else it
                }
            }
            else fetchStableReleases(forceRefresh = forceRefresh).map { list ->
                fallbackPublishedBundleRelease(list, prerelease)?.let {
                    if (isOfficialGitHub) {
                        it.copy(publicKey = it.publicKey ?: RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY)
                    } else it
                }
            }
        }

    /** Reads the pinned signing key directly from disk. */
    fun readSigningKey(): String? =
        File(PatchCache.sourceDir(cacheKey), SIGNING_KEY_FILE)
            .takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Trusts [signer] in place of the current pinned key, clearing any cached refusal so the source
     * can download releases signed by the new key. A null [signer] lets the source take unsigned bundles.
     */
    fun trustSigningKey(signer: String?) {
        val dir = PatchCache.sourceDir(cacheKey)
        val keyFile = File(dir, SIGNING_KEY_FILE)
        if (signer == null) keyFile.delete() else keyFile.writeText(signer)
        File(dir, REFUSED_RELEASE_FILE).delete()
    }

    /**
     * Only GitLab/PR paths existed when historic GitHub cache aliases could
     * occur. A newly introduced Codeberg source has NEVER owned that old
     * GitHub cache and may not import or be held hostage by its signer pin.
     */
    fun hasUnresolvedLegacyTrust(): Boolean = when (remoteSource.provider) {
        PatchProvider.GITLAB, PatchProvider.GITHUB_PR ->
            PatchCache.unresolvedLegacyTrust(repoPath, cacheKey)
        PatchProvider.GITHUB, PatchProvider.CODEBERG -> false
    }

    /**
     * Offline use is strictly read-only and requires a previously pinned local
     * source signer (or the builtin GitHub signing key). Online download paths
     * may enroll a newly seen signer, but an offline file never may: cached
     * bytes and filenames alone are not evidence of their remote provenance.
     */
    internal class MissingCachedSignerException(repoPath: String) : SecurityException(
        "Offline cache for $repoPath has no pinned signing key; reconnect and review a fresh bundle"
    )

    fun verifyCachedBundleForOffline(file: File): Result<File> = runCatching {
        if (hasUnresolvedLegacyTrust()) {
            throw SecurityException("Ambiguous legacy signer trust cannot authorize offline patches")
        }
        val cacheDirectory = PatchCache.sourceDir(cacheKey).canonicalFile
        if (!file.isFile || file.canonicalFile.parentFile != cacheDirectory) {
            throw SecurityException("Offline bundle is not a regular file in this source's cache")
        }
        val expected = readSigningKey() ?: officialSigningKey
            ?: throw MissingCachedSignerException(repoPath)
        val actual = PatchBundleSignature.verify(file)
        if (actual != expected) {
            // A cached attack or corruption must never offer a signer-change
            // approval prompt. Such prompts require fresh online evidence.
            throw SecurityException(
                "Offline cache signature mismatch for $repoPath; reconnect and download the bundle again"
            )
        }
        file
    }

    /** UI cache badges and offline lists must never treat an unverified file as ready. */
    fun getVerifiedCachedFile(release: Release): File? =
        PatchCache.getCachedFile(cacheKey, release)?.takeIf {
            verifyCachedBundleForOffline(it).isSuccess
        }

    /**
     * A refused-release marker (or historical provider alias) is local,
     * mutable metadata, never cryptographic signer evidence. A review
     * request must inspect a freshly fetched bundle in an isolated file.
     * The probe is neither cached as an MPP nor permitted to enroll trust.
     */
    private suspend fun inspectFreshSignerForReview(
        asset: app.morphe.engine.model.ReleaseAsset,
        onProgress: (Float) -> Unit,
    ): Result<File> {
        val probe = try {
            File.createTempFile(".morphe-signer-review-", ".pending", PatchCache.sourceDir(cacheKey))
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return try {
            val downloaded = remoteSource.downloadAsset(asset, probe) { read, total ->
                if (total != null && total > 0) {
                    onProgress((read.toFloat() / total).coerceIn(0f, 1f))
                }
            }.getOrThrow()
            if (!probe.isFile || java.nio.file.Files.isSymbolicLink(probe.toPath()) ||
                downloaded.canonicalFile != probe.canonicalFile
            ) {
                throw SecurityException("Source did not download to the isolated signer-review file")
            }
            val observed = PatchBundleSignature.verify(probe)
            if (observed.isNullOrBlank()) {
                Result.failure(SecurityException(
                    "A fresh unsigned bundle cannot authorize a rejected or ambiguous signer"
                ))
            } else {
                Result.failure(PatchBundleSignerChangedException(observed))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            if (!probe.delete() && probe.exists()) {
                Logger.warn("Signer-review temporary download could not be removed from isolated cache")
            }
        }
    }

    /** Downloads the patch `.mpp` for [release], returning the cached file if already downloaded. */
    suspend fun downloadPatches(
        release: Release,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        val asset = release.findPatchAsset()
            ?: return@withContext Result.failure(
                Exception("No .mpp patch files found in release ${release.tagName}")
            )

        val targetFile = runCatching { PatchCache.cachedFile(cacheKey, release, asset) }
            .getOrElse { cause ->
                return@withContext Result.failure(
                    SecurityException("Unsafe remote patch release filename or cache location", cause)
                )
            }

        if (hasUnresolvedLegacyTrust()) {
            // An old signer/refusal from a different provider cannot be
            // inherited or presented as a trusted new signer.
            return@withContext inspectFreshSignerForReview(asset, onProgress)
        }

        val refusedFile = File(PatchCache.sourceDir(cacheKey), REFUSED_RELEASE_FILE)
        val releaseMarker = listOf(release.tagName, release.createdAt ?: release.publishedAt.orEmpty(), (readSigningKey() ?: release.publicKey ?: officialSigningKey).orEmpty()).joinToString("|")
        val refused = refusedFile.takeIf { it.exists() }?.readLines()
        if (refused?.firstOrNull() == releaseMarker) {
            // Even the saved signer line may be modified locally. Never
            // elevate it to an owner-trust prompt without a real fresh MPP.
            return@withContext inspectFreshSignerForReview(asset, onProgress)
        }

        PatchCache.getCachedFile(cacheKey, release)?.let { cachedFile ->
            // Cached bytes can never provide signer-change evidence for a new
            // owner trust prompt: only fresh online verified downloads may.
            val verification = verifyCachedBundleForOffline(cachedFile)
            if (verification.isSuccess) {
                return@withContext verification.mapCatching { verified ->
                    Logger.info("Using verified cached patches: ${verified.absolutePath} (${verified.length()} bytes)")
                    refusedFile.delete()
                    onProgress(1f)
                    verified
                }
            }
            // An unpinned cache is not offline evidence. Re-enter the existing
            // fresh remote download and verification path instead of trusting
            // the cached bytes or preventing the source from recovering online.
            // Every other integrity, path or legacy-trust failure remains closed.
            if (verification.exceptionOrNull() !is MissingCachedSignerException) {
                return@withContext verification
            }
            Logger.info("Unpinned cache for $repoPath requires a fresh remote download")
        }

        // Freeze the source trust pin BEFORE the first network byte is fetched.
        // Reading it only after download lets a concurrent trust change be
        // silently mistaken for the trust that authorized this request.
        val pinnedBefore = readSigningKey()
        // Stream into an isolated, non-MPP staging file; never overwrite a
        // live cache entry until the complete bundle signature is verified.
        val pending = try {
            File.createTempFile(".morphe-bundle-", ".pending", PatchCache.sourceDir(cacheKey))
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        return@withContext try {
            val downloaded = remoteSource.downloadAsset(asset, pending) { bytesRead, length ->
                if (length != null && length > 0L) {
                    onProgress((bytesRead.toFloat() / length).coerceIn(0f, 1f))
                }
            }.getOrThrow()
            if (!pending.isFile || java.nio.file.Files.isSymbolicLink(pending.toPath()) ||
                downloaded.canonicalFile != pending.canonicalFile
            ) {
                throw SecurityException("Remote download returned an unexpected staging path")
            }

            val signer = verifyFreshSigner(pending, release.publicKey)
            // A trust change during network I/O must not inherit stale approval.
            if (readSigningKey() != pinnedBefore) {
                throw SecurityException("Patch signer trust changed during download")
            }
            val checkedTarget = PatchCache.cachedFile(cacheKey, release, asset)
            if (checkedTarget.canonicalFile != targetFile.canonicalFile) {
                throw SecurityException("Patch cache destination changed during download")
            }
            try {
                java.nio.file.Files.move(
                    pending.toPath(), targetFile.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(
                    pending.toPath(), targetFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
            if (signer != null && pinnedBefore == null) {
                File(PatchCache.sourceDir(cacheKey), SIGNING_KEY_FILE).writeText(signer)
            }
            refusedFile.delete()
            onProgress(1f)
            Result.success(targetFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: PatchBundleSignerChangedException) {
            // Only a freshly signature-verified bundle reaches this path.
            refusedFile.writeText(listOf(releaseMarker, e.signer.orEmpty()).joinToString("\n"))
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            if (!pending.delete() && pending.exists()) {
                Logger.warn("Unpublished patch staging file could not be removed")
            }
        }
    }

    /**
     * Verify a fresh download without committing signer trust. A verified
     * signer can be enrolled only after its staged bundle is published.
     */
    private fun verifyFreshSigner(bundle: File, publishedKey: String? = null): String? {
        val expected = readSigningKey() ?: publishedKey ?: officialSigningKey
        val signer = PatchBundleSignature.verify(bundle)
        if (expected != null && signer != expected) {
            throw PatchBundleSignerChangedException(signer)
        }
        return signer
    }

    /** Deletes cached releases and on-disk patch files. */
    fun clearCache(): Boolean {
        cachedReleases = null
        lastFailureResult = null
        cachedManifests.clear()
        failedManifests.clear()
        cacheTimestamp = 0L
        lastCacheHitLogTimestamp = 0L
        return PatchCache.clearSource(cacheKey)
    }
}
