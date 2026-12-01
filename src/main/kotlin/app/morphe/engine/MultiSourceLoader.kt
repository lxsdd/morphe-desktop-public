/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import app.morphe.engine.util.Logger
import app.morphe.engine.model.PatchMetadata
import app.morphe.engine.patches.SupportedAppCatalog.toMetadata
import app.morphe.engine.workspace.WorkspaceManager
import app.morphe.patcher.patch.Patch
import app.morphe.patcher.patch.loadPatchesFromJar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

/** Loads patches in parallel from multiple patch bundle files. */
object MultiSourceLoader {

    /**
     * Stream SHA-256 rather than trusting a pathname, size or mtime: a bundle
     * replaced with same-sized, timestamp-preserved bytes cannot reuse metadata.
     */
    internal fun contentFingerprint(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(chunk)
                if (count == -1) break
                if (count > 0) digest.update(chunk, 0, count)
            }
        }
        return "${file.canonicalPath}:${HexFormat.of().formatHex(digest.digest())}"
    }

    private class ParsedBundle(val fingerprint: String, val patches: Set<Patch>) {
        val metadata: List<PatchMetadata> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            patches.map { it.toMetadata() }
        }
    }

    private val parsedCache = ConcurrentHashMap<String, ParsedBundle>()

    /** Metadata belongs to the exact set returned by the successful loader. */
    fun metadataOf(source: LoadedSource): List<PatchMetadata> =
        parsedCache[source.sourceId]?.takeIf {
            source.isSuccess && it.patches === source.patches
        }?.metadata ?: source.patches.map { it.toMetadata() }

    /**
     * Only the same verified bytes can serve a catalog lookup. Absent/unreadable
     * file or unknown entry falls back to the original normal loading path.
     */
    fun cachedMetadata(file: File): List<PatchMetadata>? {
        if (parsedCache.isEmpty()) return null
        val fingerprint = runCatching { contentFingerprint(file) }.getOrNull() ?: return null
        return parsedCache.values.firstOrNull { it.fingerprint == fingerprint }?.metadata
    }


    data class SourceInput(
        val sourceId: String,
        val sourceName: String,
        val patchFile: File,
    )

    data class LoadedSource(
        val sourceId: String,
        val sourceName: String,
        val patches: Set<Patch>,
        val error: Throwable? = null,
    ) {
        val isSuccess: Boolean get() = error == null
    }

    data class Result(
        val perSource: List<LoadedSource>,
        val allPatches: Set<Patch>,
        // Maps each deduplicated patch to the source IDs that contain it.
        val patchToSourceIds: Map<Patch, Set<String>>,
    )

    /** Loads patches from each input source in parallel using temporary shadow copies. */
    suspend fun load(inputs: List<SourceInput>): Result = coroutineScope {
        val loaded = inputs.map { input ->
            async(Dispatchers.IO) { loadOne(input) }
        }.awaitAll()

        // Deduplicate identical patches while tracking all contributing sources.
        val allPatches = loaded.flatMap { it.patches }.toSet()
        val patchToSourceIds: Map<Patch, Set<String>> = loaded
            .flatMap { src -> src.patches.map { it to src.sourceId } }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }

        Result(
            perSource = loaded,
            allPatches = allPatches,
            patchToSourceIds = patchToSourceIds,
        )
    }

    private suspend fun loadOne(input: SourceInput): LoadedSource = withContext(Dispatchers.IO) {
        try {
            // Only genuinely newer engine requirements fail preflight. Older
            // compiled bundles intentionally reach Morphe's backward-compatible
            // loader. Keep errors isolated to their own source and preserve
            // sibling sources; never treat a version number as load success.
            PatcherCompatibility.incompatibilityMessage(input.patchFile)?.let { message ->
                throw PatchBundleIncompatibleException(
                    message = message,
                    requiredPatcherVersion = PatcherCompatibility.requiredPatcherVersion(input.patchFile),
                    currentPatcherVersion = PatcherCompatibility.currentPatcherVersion,
                    appVersion = UpdateChecker.currentVersion(),
                )
            }
            val fingerprint = contentFingerprint(input.patchFile)
            parsedCache[input.sourceId]?.takeIf { it.fingerprint == fingerprint }?.let { parsed ->
                // Reuse only after the real PatcherCompatibility check above.
                if (contentFingerprint(input.patchFile) != fingerprint) {
                    throw IllegalStateException("Patch bundle changed during source preflight")
                }
                Logger.info("MultiSourceLoader: reused ${parsed.patches.size} patches for '${input.sourceName}'")
                return@withContext LoadedSource(
                    sourceId = input.sourceId,
                    sourceName = input.sourceName,
                    patches = parsed.patches,
                )
            }

            // Keep old shadow-copy behavior; never parse directly from a mutable
            // original file. Only cache when the copy and original are identical.
            val tempCopy = WorkspaceManager.createShadowCopy(input.patchFile, prefix = "morphe-mp-${input.sourceId}")
            val patches = loadPatchesFromJar(setOf(tempCopy))
            if (contentFingerprint(input.patchFile) != fingerprint ||
                contentFingerprint(tempCopy).substringAfterLast(':') != fingerprint.substringAfterLast(':')
            ) {
                throw IllegalStateException("Patch bundle bytes changed while loading")
            }
            parsedCache[input.sourceId] = ParsedBundle(fingerprint, patches)
            Logger.info("MultiSourceLoader: loaded ${patches.size} patches from '${input.sourceName}'")
            LoadedSource(
                sourceId = input.sourceId,
                sourceName = input.sourceName,
                patches = patches,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            parsedCache.remove(input.sourceId)
            // Catch LinkageErrors and exceptions from incompatible patcher bundles without failing other sources.
            val req = PatcherCompatibility.requiredPatcherVersion(input.patchFile)
            val cur = PatcherCompatibility.currentPatcherVersion
            val appVer = UpdateChecker.currentVersion()
            val versionMsg = PatcherCompatibility.incompatibilityMessage(input.patchFile)
            val error: Throwable = when {
                versionMsg != null -> PatchBundleIncompatibleException(
                    message = versionMsg,
                    requiredPatcherVersion = req,
                    currentPatcherVersion = cur,
                    appVersion = appVer,
                    cause = e,
                )
                e is LinkageError -> PatchBundleIncompatibleException(
                    message = "This patch bundle is incompatible with current Morphe patcher: ${e.readableMessage()}",
                    requiredPatcherVersion = req ?: "?",
                    currentPatcherVersion = cur ?: "?",
                    appVersion = appVer ?: "?",
                    cause = e,
                )
                else -> PatchSourceLoadException(e.readableMessage(), e)
            }
            Logger.warn(
                "MultiSourceLoader: failed to load '${input.sourceName}': ${error.message}",
                e,
            )
            System.err.println("MultiSourceLoader: failed to load '${input.sourceName}': ${error.message}")
            e.printStackTrace(System.err)
            LoadedSource(
                sourceId = input.sourceId,
                sourceName = input.sourceName,
                patches = emptySet(),
                error = error,
            )
        }
    }
}
