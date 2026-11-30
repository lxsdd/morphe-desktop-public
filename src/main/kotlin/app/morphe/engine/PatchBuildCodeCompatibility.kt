/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

/** No matching version: no declared build restriction; package/version checked separately.
 * Empty/null versionCodes: unrestricted. Explicit allowlist requires actual APK code.
 */
internal fun matchesDeclaredBuildCodes(targetBuildCodes: List<Set<Int>?>, apkBuildCode: Long?): Boolean =
    targetBuildCodes.isEmpty() || targetBuildCodes.any { allowed ->
        allowed.isNullOrEmpty() ||
            (apkBuildCode != null && allowed.any { it.toLong() == apkBuildCode })
    }
