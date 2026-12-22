package app.morphe.gui.ui.screens.home

import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.patches.PatchBundleLoader
import app.morphe.engine.util.FileChecksum
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.util.EnabledSourcesLoader
import app.morphe.gui.util.PatchSourceNaming
import java.io.File
import java.nio.file.Files

/**
 * A previous patch history record is not the manifest of a newly selected APK.
 * Never use a remembered version or a file-name heuristic to validate a new input.
 */
internal fun verifiedRepatchVersion(
    expectedPackage: String,
    inspectedPackage: String,
    inspectedVersion: String?,
): String {
    require(expectedPackage.isNotBlank() && inspectedPackage == expectedPackage) {
        "The selected APK belongs to a different app: $inspectedPackage (expected $expectedPackage)."
    }
    val version = inspectedVersion?.trim().orEmpty()
    require(version.isNotBlank() && !version.equals("unknown", ignoreCase = true)) {
        "The selected APK's version could not be verified from its Android manifest."
    }
    return version
}

/**
 * Records the actual bundle bytes, not a version guessed from an .mpp filename
 * or copied from a previous patch history record.
 *
 * A source identity is confirmed only for one exact already-loaded file, or
 * one explicitly configured LOCAL file. Name-only matches cannot borrow an
 * unrelated source's update history. Version discrepancies remain UNVERIFIED.
 */
internal fun captureRepatchSourceSnapshot(
    file: File,
    loadedSources: List<EnabledSourcesLoader.ResolvedSource>,
    configuredSources: List<PatchSource>,
    selectedSourceName: String? = null,
): PatchedAppRecord.PatchedSourceSnapshot {
    require(file.isFile && file.length() > 0L) {
        "Selected patch bundle is missing or empty: ${file.path}"
    }
    val digest = FileChecksum.sha256(file)
    fun sameFile(candidate: File?): Boolean = candidate != null &&
        runCatching { Files.isSameFile(file.toPath(), candidate.toPath()) }.getOrDefault(false)

    val loaded = loadedSources.filter {
        it.error == null && sameFile(it.patchFile)
    }.singleOrNull()
    val local = configuredSources.filter {
        it.enabled && it.type == PatchSourceType.LOCAL &&
            sameFile(it.filePath?.let(::File))
    }.singleOrNull()

    fun usableVersion(raw: String?): String? = raw?.trim()?.takeUnless {
        it.isEmpty() || it.equals("unknown", true) || it.equals("na", true)
    }
    val embedded = usableVersion(PatchBundleLoader.extractVersion(file))
    val resolved = usableVersion(loaded?.resolvedVersion)
    val versionConflict = embedded != null && resolved != null &&
        !embedded.removePrefix("v").equals(resolved.removePrefix("v"), ignoreCase = true)
    // Even an explicitly local source must not be presented as verified when
    // its embedded manifest disagrees with the resolver of the same file.
    val actualSource = if (versionConflict) null else loaded?.source ?: local
    val fallbackName = PatchSourceNaming.resolveSourceName(
        file = file, candidateName = selectedSourceName, sources = configuredSources,
    )
    return PatchedAppRecord.PatchedSourceSnapshot(
        sourceId = actualSource?.id ?: "unverified-bundle-${digest.take(20)}",
        sourceName = actualSource?.name ?: fallbackName,
        version = embedded ?: resolved?.takeUnless { versionConflict } ?: "unknown",
        artifactSha256 = digest,
    )
}

/**
 * Records ONLY bundles actually handed to a patch run. Irrelevant cached
 * sources never enter the saved history, regardless of display names.
 */
internal fun capturePatchRunSourceSnapshots(
    patchFiles: List<File>,
    loadedSources: List<EnabledSourcesLoader.ResolvedSource>,
    configuredSources: List<PatchSource>,
): List<PatchedAppRecord.PatchedSourceSnapshot> {
    require(patchFiles.isNotEmpty()) { "No patch bundles were selected for this run." }
    return patchFiles.map { captureRepatchSourceSnapshot(it, loadedSources, configuredSources) }
}

/**
 * Expert execution re-captures every bundle just before PatchEngine starts.
 * Preserve an earlier *loaded-file verified* source identity only when the
 * source's exact SHA-256 and embedded manifest version are unchanged. Name
 * matches, old version guesses or unmatched files never grant source trust.
 */
internal fun retainVerifiedSourceIdentityOnUnchangedBytes(
    recaptured: PatchedAppRecord.PatchedSourceSnapshot,
    previous: PatchedAppRecord.PatchedSourceSnapshot?,
): PatchedAppRecord.PatchedSourceSnapshot {
    val old = previous ?: return recaptured
    val currentSha = recaptured.artifactSha256
    val earlierSha = old.artifactSha256
    if (currentSha == null || earlierSha == null ||
        !currentSha.equals(earlierSha, ignoreCase = true) ||
        old.sourceId.startsWith("unverified-bundle-") ||
        old.sourceId.isBlank() ||
        old.version.trim().removePrefix("v") != recaptured.version.trim().removePrefix("v")
    ) return recaptured
    return recaptured.copy(sourceId = old.sourceId, sourceName = old.sourceName)
}
