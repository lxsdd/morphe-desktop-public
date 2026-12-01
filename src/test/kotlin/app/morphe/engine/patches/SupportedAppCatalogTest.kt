/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.patches

import app.morphe.engine.model.CompatiblePackage
import app.morphe.engine.model.PatchMetadata
import app.morphe.engine.model.VersionStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class SupportedAppCatalogTest {

    private fun appWith(versions: List<String>, experimental: List<String> = emptyList()) =
        SupportedAppCatalog.extractSupportedAppsFromMetadata(
            listOf(
                PatchMetadata(
                    name = "Patch",
                    compatiblePackages = listOf(
                        CompatiblePackage(
                            name = "com.example.app",
                            versions = versions,
                            experimentalVersions = experimental,
                        )
                    ),
                )
            )
        ).single()

    @Test
    fun `supported versions are listed newest first`() {
        val app = appWith(listOf("9.40.51", "10.1.0", "10.0.2"))

        assertEquals(listOf("10.1.0", "10.0.2", "9.40.51"), app.supportedVersions)
        assertEquals("10.1.0", app.recommendedVersion)
    }

    @Test
    fun `experimental versions are listed newest first`() {
        val app = appWith(listOf("1.0.0"), experimental = listOf("9.9.0", "10.0.0"))

        assertEquals(listOf("10.0.0", "9.9.0"), app.experimentalVersions)
    }

    @Test
    fun `build-specific metadata rejects wrong and unknown APK build codes`() {
        val patch = PatchMetadata(
            name = "Build restricted",
            compatiblePackages = listOf(CompatiblePackage(
                name = "com.example.app",
                versions = listOf("1.2.3"),
                versionBuildCodes = mapOf("1.2.3" to setOf(100, 200)),
            )),
        )
        assertEquals(true, patch.isCompatibleWith("com.example.app", "1.2.3", versionCode = 100L))
        assertEquals(true, patch.isCompatibleWith("com.example.app", "1.2.3", versionCode = 200L))
        assertEquals(false, patch.isCompatibleWith("com.example.app", "1.2.3", versionCode = 300L))
        assertEquals(false, patch.isCompatibleWith("com.example.app", "1.2.3"))
        assertEquals(false, patch.isCompatibleWith("other.app", "1.2.3", versionCode = 100L))
        assertEquals(false, patch.isCompatibleWith("com.example.app", "1.2.4", versionCode = 100L))
    }

    @Test
    fun `unrestricted versions preserve old behavior and experimental channel`() {
        val patch = PatchMetadata(name = "Generic", compatiblePackages = listOf(CompatiblePackage(
            name = "com.example.app", versions = listOf("1.2.3"),
            experimentalVersions = listOf("1.2.4"),
            versionBuildCodes = mapOf("1.2.3" to emptySet()),
        )))
        assertEquals(true, patch.isCompatibleWith("com.example.app", "1.2.3"))
        assertEquals(true, patch.isCompatibleWith("com.example.app", "1.2.3", versionCode = 999L))
        assertEquals(true, patch.isCompatibleWith("com.example.app", "1.2.4"))
        assertEquals(false, patch.isCompatibleWith("com.example.app", "1.2.4", includeExperimental = false))
    }

    @Test
    fun `the newest supported version is reported as the latest stable`() {
        val app = appWith(listOf("9.40.51", "10.1.0"))

        assertEquals(VersionStatus.RECOMMENDED, resolveVersionStatus("10.1.0", app).status)
    }
}
