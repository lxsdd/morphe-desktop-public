package app.morphe.engine

import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.util.FileChecksum
import java.io.File

/**
 * Only an omitted source snapshot is UNKNOWN. A provided snapshot is an
 * affirmative assertion and must bind to every selected MPP in positional
 * order. Never let a mutated MPP inherit previously checked source status.
 */
internal fun verifyHistorySourceInputs(
    patchFiles: List<File>,
    snapshots: List<PatchedAppRecord.PatchedSourceSnapshot>,
): String? {
    if (snapshots.isEmpty()) return null
    if (patchFiles.isEmpty() || snapshots.size != patchFiles.size) {
        return "Patch source evidence does not match the selected bundles. Reload sources before patching."
    }
    for (index in patchFiles.indices) {
        val file = patchFiles[index]
        val expected = snapshots[index].artifactSha256
        if (expected == null || !expected.matches(Regex("[a-fA-F0-9]{64}"))) {
            return "Patch source checksum evidence is incomplete for ${file.name}. Reload sources before patching."
        }
        val real = try {
            require(file.isFile && file.length() > 0) { "Missing or empty bundle" }
            FileChecksum.sha256(file)
        } catch (_: Exception) {
            return "Selected patch bundle cannot be verified: ${file.name}. Reload sources before patching."
        }
        if (!expected.equals(real, ignoreCase = true)) {
            return "Selected patch bundle changed since source verification: ${file.name}. Reload sources before patching."
        }
    }
    return null
}

/**
 * Publishing a patched APK is not a complete *recorded* patch operation.
 * Do not show a successful run or offer installation when history persistence
 * failed. The published output remains untouched; the error explains this.
 */
internal data class PatchHistoryCompletion(val success: Boolean, val failure: String?)

internal fun patchHistoryCompletion(
    patchedApkSucceeded: Boolean,
    recordHistory: Boolean,
    historySaved: Boolean,
    historyFailure: String?,
): PatchHistoryCompletion = when {
    !patchedApkSucceeded -> PatchHistoryCompletion(false, null)
    !recordHistory -> PatchHistoryCompletion(true, null)
    historySaved && historyFailure == null -> PatchHistoryCompletion(true, null)
    else -> PatchHistoryCompletion(
        false,
        historyFailure ?: "Patched APK saved, but the verified patch history was not persisted.",
    )
}
