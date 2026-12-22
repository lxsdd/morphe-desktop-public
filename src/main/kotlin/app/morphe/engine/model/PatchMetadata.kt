/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.model

import app.morphe.engine.options.PatchOption
import app.morphe.engine.apk.ApkFormFactor
import java.io.File
import app.morphe.patcher.patch.ApkArchitecture
import app.morphe.patcher.patch.AvailabilityResolver
import app.morphe.patcher.patch.FormFactor
import app.morphe.patcher.patch.InstallerType
import app.morphe.patcher.patch.PatchAvailability
import app.morphe.patcher.patch.SupportedAbi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Metadata for a single patch from a patch bundle. */
@Serializable
data class PatchMetadata(
    val name: String,
    val description: String = "",
    val compatiblePackages: List<CompatiblePackage> = emptyList(),
    val options: List<PatchOption> = emptyList(),
    val isEnabled: Boolean = true,
    val category: String? = null,
    @Transient val availabilityResolver: AvailabilityResolver? = null,
) {
    /** True if the patch applies to any app rather than specific packages. */
    val isUniversal: Boolean
        get() = compatiblePackages.isEmpty()

    /** Unique ID derived from patch name, compatible packages, and description hash. */
    val uniqueId: String
        get() {
            val packages = compatiblePackages.joinToString(",") { it.name }
            val descHash = description.hashCode().toString(16)
            return "$name|$packages|$descHash"
        }

    /** Checks if this patch explicitly supports the given package and version. */
    fun isCompatibleWith(
        packageName: String,
        versionName: String? = null,
        includeExperimental: Boolean = true,
        versionCode: Long? = null,
    ): Boolean {
        return compatiblePackages.any { pkg ->
            pkg.name == packageName && (
                versionName == null ||
                (pkg.versions.isEmpty() && pkg.experimentalVersions.isEmpty()) ||
                pkg.versions.contains(versionName) ||
                (includeExperimental && pkg.experimentalVersions.contains(versionName))
            ) && run {
                // A build-restricted version must have the APK's actual code.
                // Unknown code never proves support; empty codes are unrestricted.
                val codes = versionName?.let {
                    pkg.versionBuildCodes[it.removePrefix("v")] ?: pkg.versionBuildCodes[it]
                }
                codes == null || codes.isEmpty() ||
                    (versionCode != null && codes.any { it.toLong() == versionCode })
            }
        }
    }
}


/** Narrows only the chosen package entry; unrelated package declarations stay intact. */
fun PatchMetadata.forBuild(packageName: String, formFactor: FormFactor): PatchMetadata? {
    val kept = compatiblePackages.filter {
        it.name != packageName || it.formFactor == null || it.formFactor == formFactor
    }
    return when {
        kept.size == compatiblePackages.size -> this
        kept.none { it.name == packageName } -> null
        else -> copy(compatiblePackages = kept)
    }
}

/** Form factors declared by all enabled sources, not only the first bundle. */
fun Iterable<PatchMetadata>.formFactorsOf(packageName: String): Set<FormFactor> =
    flatMap { it.compatiblePackages }
        .filter { it.name == packageName }
        .mapNotNullTo(mutableSetOf()) { it.formFactor }

/** Unknown archive/manifest means no narrowing; never infer form factor from a device. */
fun List<PatchMetadata>.forBuildIn(packageName: String, apk: File): List<PatchMetadata> {
    val factor = ApkFormFactor.narrowing(formFactorsOf(packageName), apk) ?: return this
    return mapNotNull { it.forBuild(packageName, factor) }
}

/** Upstream Desktop 2.6.0-dev.1 d3f421e: distinguish builds per source. */
fun List<PatchMetadata>.splitsBuildsOf(packageName: String): Boolean =
    formFactorsOf(packageName).size > 1

/** Another source's TV/Wear declaration must not trim a phone-only source. */
fun Collection<List<PatchMetadata>>.forBuildIn(
    packageName: String, apk: File,
): List<List<PatchMetadata>> {
    val splitting = firstOrNull { it.splitsBuildsOf(packageName) } ?: return toList()
    val factor = ApkFormFactor.narrowing(splitting.formFactorsOf(packageName), apk)
        ?: return toList()
    return map { source ->
        if (source.splitsBuildsOf(packageName))
            source.mapNotNull { it.forBuild(packageName, factor) }
        else source
    }
}

@Serializable
data class CompatiblePackage(
    val name: String,
    val displayName: String? = null,
    val versions: List<String> = emptyList(),
    val experimentalVersions: List<String> = emptyList(),
    val appIconColor: String? = null,
    val versionBuildCodes: Map<String, Set<Int>> = emptyMap(),
    /** The build code of each ABI per version, for the versions that declare them. */
    val versionAbiBuildCodes: Map<String, Map<SupportedAbi, Int>> = emptyMap(),
    /** Device form factor of the app. Null when the bundle does not say, which is a phone app. */
    val formFactor: FormFactor? = null,
)

/** UI-facing lock state derived from a patch's availability resolver for the current install target. */
enum class PatchLockState {
    NONE,
    LOCKED_ON,
    LOCKED_OFF,
}

fun PatchMetadata.lockState(
    installerType: InstallerType,
    apkArchitecture: ApkArchitecture = ApkArchitecture.UNIVERSAL,
    enforceRequired: Boolean = false,
): PatchLockState {
    val resolver = availabilityResolver ?: return PatchLockState.NONE
    return when (resolver.resolve(installerType, apkArchitecture)) {
        PatchAvailability.REQUIRED -> if (enforceRequired) PatchLockState.LOCKED_ON else PatchLockState.NONE
        PatchAvailability.UNAVAILABLE -> PatchLockState.LOCKED_OFF
        PatchAvailability.ENABLED,
        PatchAvailability.DISABLED -> PatchLockState.NONE
    }
}
