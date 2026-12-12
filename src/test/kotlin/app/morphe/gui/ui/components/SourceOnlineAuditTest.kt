package app.morphe.gui.ui.components

import app.morphe.engine.patches.SourceReleaseCandidates
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** No network, signer, local cache or user device is accessed. */
class SourceOnlineAuditTest {
    private fun source(id: String, type: PatchSourceType, url: String? = null) =
        PatchSource(id = id, name = id, type = type, url = url)

    @Test
    fun `only enabled published remote sources receive a catalog audit`() {
        assertTrue(mayAuditPublishedSource(source("official", PatchSourceType.DEFAULT)))
        assertTrue(mayAuditPublishedSource(source("gh", PatchSourceType.GITHUB, "https://github.com/acme/patches")))
        assertTrue(mayAuditPublishedSource(source("gl", PatchSourceType.GITLAB, "https://gitlab.com/acme/patches")))
        assertTrue(mayAuditPublishedSource(source("cb", PatchSourceType.CODEBERG, "https://codeberg.org/acme/patches")))
        assertFalse(mayAuditPublishedSource(source("cb-wrong", PatchSourceType.CODEBERG, "https://gitlab.com/acme/patches")))
        assertFalse(mayAuditPublishedSource(source("pr", PatchSourceType.GITHUB, "https://github.com/acme/patches/pull/42")))
        assertFalse(mayAuditPublishedSource(source("local", PatchSourceType.LOCAL)))
        assertFalse(mayAuditPublishedSource(source("unknown", PatchSourceType.GITHUB, "https://evil.example/patches")))
        assertFalse(mayAuditPublishedSource(
            source("disabled", PatchSourceType.GITHUB, "https://github.com/acme/patches").copy(enabled = false)
        ))
    }

    @Test
    fun `late source results cannot cross remote identity or channel changes`() {
        val first = source("a", PatchSourceType.GITHUB, "https://github.com/acme/patches")
        assertTrue(sameSourceAuditIdentity(first, first.copy(name = "Renamed")))
        assertFalse(sameSourceAuditIdentity(first, first.copy(url = "https://github.com/other/patches")))
        assertFalse(sameSourceAuditIdentity(first, first.copy(usePreRelease = true)))
        assertFalse(sameSourceAuditIdentity(first, first.copy(useExperimentalVersions = true)))
        assertFalse(sameSourceAuditIdentity(first, first.copy(enabled = false)))
        assertFalse(sameSourceAuditIdentity(first, null))
        assertFalse(sameSourceAuditIdentity(first,
            source("other", PatchSourceType.GITHUB, "https://github.com/acme/patches")))
    }

    @Test
    fun `catalog result never claims compatible app patches`() {
        val result = SourceOnlineAudit.Checked(
            alternatives = SourceReleaseCandidates(stableTag = "v2.5.0", experimentalTag = "v2.6.0-dev.10"),
            comparableToLoadedVersion = true,
        )
        assertTrue(result.alternatives.hasCandidates)
        assertTrue(result.comparableToLoadedVersion)
        // The result cannot carry an APK, a signing approval or a patch application command.
    }
}
