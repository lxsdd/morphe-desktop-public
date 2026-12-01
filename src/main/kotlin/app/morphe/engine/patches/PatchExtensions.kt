/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.patches

import app.morphe.patcher.patch.FormFactor
import app.morphe.patcher.patch.Patch
import app.morphe.patcher.patch.SupportedAbi

/** The CLI uses the source-declared form factor, not a guessed package/device type. */
fun FormFactor?.displayLabel(): String? = when (this) {
    FormFactor.TV -> "TV"
    FormFactor.WEARABLE -> "Wear OS"
    FormFactor.AUTOMOTIVE -> "Automotive"
    FormFactor.MOBILE, null -> null
}


/** All relevant declared build classes across the actually loaded patch sources. */
fun Iterable<Patch>.formFactorsOf(packageName: String): Set<FormFactor> =
    flatMap { it.compatibility.orEmpty() }
        .filter { it.packageName == packageName }
        .mapNotNullTo(mutableSetOf()) { it.formFactor }

/** A forced version override cannot make a phone-only patch valid for a TV build. */
fun Patch.appliesToFormFactor(packageName: String, formFactor: FormFactor?): Boolean {
    if (formFactor == null) return true
    val entries = compatibility?.filter { it.packageName == packageName }.orEmpty()
    return entries.isEmpty() || entries.any { it.formFactor == null || it.formFactor == formFactor }
}

fun Patch.versionCodesFor(
    packageName: String?,
    versionName: String,
): Map<SupportedAbi, Int>? {
    val compat = compatibility ?: return null
    return compat
        .filter { packageName == null || it.packageName == null || it.packageName == packageName }
        .flatMap { it.targets }
        .find { it.version == versionName && !it.versionCodes.isNullOrEmpty() }
        ?.versionCodes
}

fun Iterable<Patch>.versionCodesFor(
    packageName: String?,
    versionName: String,
): Map<SupportedAbi, Int>? =
    firstNotNullOfOrNull { it.versionCodesFor(packageName, versionName) }

fun Patch.isCompatibleWith(
    packageName: String,
    includeExperimental: Boolean,
    includeUniversalPatches: Boolean,
): Boolean {
    val compat = compatibility ?: return includeUniversalPatches

    return compat.any { entry ->
        when {
            entry.packageName == null -> includeUniversalPatches
            entry.packageName != packageName -> false
            else -> {
                entry.targets.any { target ->
                    includeExperimental || !target.isExperimental
                }
            }
        }
    }
}

fun Patch.supportedVersionsFor(packageName: String): List<String>? {
    val compat = compatibility ?: return null

    val matching = compat.filter { it.packageName == packageName }
    if (matching.isEmpty()) {
        val hasUniversalEntry = compat.any { it.packageName == null }
        return if (hasUniversalEntry) null else emptyList()
    }
    val versions = matching.flatMap { entry -> entry.targets.mapNotNull { it.version } }
    return versions.ifEmpty { null }
}

fun Patch.compatibleVersionsForDisplay(
    includeExperimental: Boolean,
): List<Pair<String?, List<String>>> {
    val compat = compatibility ?: return emptyList()

    return compat.map { entry ->
        val versions = entry.targets
            .filter { includeExperimental || !it.isExperimental }
            .mapNotNull { it.version }
        entry.packageName to versions
    }
}
