/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import app.morphe.engine.util.Logger
import app.morphe.engine.util.isNewerVersion
import app.morphe.patcher.patch.PatchBundleManifest
import java.io.File

/** Checks patch bundle compatibility against the bundled morphe-patcher version. */
object PatcherCompatibility {

    /** Version of morphe-patcher on the classpath. */
    val currentPatcherVersion: String? get() = MorpheComponents.patcherVersion

    /** Reads the required patcher version from [mpp]'s manifest, or null if missing. */
    fun requiredPatcherVersion(mpp: File): String? =
        PatchBundleManifest.of(mpp)?.patcherVersion?.takeUnless { it.equals("na", ignoreCase = true) }

    /** Returns an explanation if [mpp] requires a newer patcher than the active build, or null if compatible. */
    fun incompatibilityMessage(mpp: File): String? {
        val manifest = PatchBundleManifest.of(mpp) ?: return null
        val required = manifest.patcherVersion ?: return null
        val current = currentPatcherVersion ?: return null
        if (!manifest.requiresNewerPatcher(current)) return null
        Logger.info("Bundle ${mpp.name} needs patcher $required, this build ships $current")
        return "This patch bundle needs Morphe Patcher $required, but this build ships $current. " +
            "Update Morphe to use it."
    }

    /**
     * Match official Morphe Desktop: an older Patcher major is not a reason
     * to reject a compiled MPP. The Patcher 2.x loader preserves legacy patch
     * APIs/behaviors using the bundle's Patcher-Version manifest attribute.
     * Only a genuinely newer engine requirement needs an update.
     *
     * Missing/malformed requirements get a normal load attempt, whose
     * actual success or failure is reported per source.
     */
    internal fun isIncompatiblePatcherVersion(required: String, current: String): Boolean =
        isNewerVersion(required, current)
}

/** A class-loader/linkage failure does NOT prove that a newer Patcher is required.
 * Keep the exact missing class separately from manifest version diagnostics.
 */
class PatchBundleLinkageException(
    message: String,
    val failedClass: String,
    cause: LinkageError,
) : Exception(message, cause)

internal val LinkageError.failedClass: String
    get() = message?.replace('/', '.')?.let { LINKED_CLASS.find(it)?.value }
        ?: this::class.java.simpleName

private val LINKED_CLASS = Regex("""[A-Za-z_][A-Za-z0-9_$]*(?:\.[A-Za-z_][A-Za-z0-9_$]*)+""")

/** Classify genuine load/linkage errors; an older major alone is not an error. */
enum class PatcherRequirementDirection { LEGACY_MAJOR, NEWER_REQUIRED, UNKNOWN }

/** Distinguishes old-major community bundles from genuinely newer requirements. */
internal fun patcherRequirementDirection(required: String?, current: String?): PatcherRequirementDirection {
    fun major(version: String?): Int? = version?.trim()?.removePrefix("v")
        ?.substringBefore('.')?.toIntOrNull()
    val requiredMajor = major(required) ?: return PatcherRequirementDirection.UNKNOWN
    val currentMajor = major(current) ?: return PatcherRequirementDirection.UNKNOWN
    return when {
        requiredMajor < currentMajor -> PatcherRequirementDirection.LEGACY_MAJOR
        requiredMajor > currentMajor -> PatcherRequirementDirection.NEWER_REQUIRED
        required != null && current != null && isNewerVersion(required, current) ->
            PatcherRequirementDirection.NEWER_REQUIRED
        else -> PatcherRequirementDirection.UNKNOWN
    }
}

/** Thrown when a patch bundle is incompatible with the current patcher version. */
class PatchBundleIncompatibleException(
    message: String,
    val requiredPatcherVersion: String? = null,
    val currentPatcherVersion: String? = null,
    val appVersion: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)
