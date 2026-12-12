package app.morphe.gui.ui.screens.home

import app.morphe.gui.util.ChangelogEntry
import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.model.PatchMetadata
import app.morphe.engine.model.CompatiblePackage
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScopedPatchChangelogProofTest {
    private val redditChange = listOf(
        ChangelogEntry(
            version = "1.1",
            date = null,
            content = "",
            scopedBullets = mapOf("Reddit" to listOf("Fix a Reddit-only patch")),
        )
    )

    @Test
    fun `missing changelog is unknown not a confirmed update`() {
        assertFalse(hasConfirmedScopedPatchChange("1.0", "1.1", null, setOf("Reddit")))
        assertFalse(hasConfirmedScopedPatchChange("1.0", "1.1", emptyList(), setOf("Reddit")))
        assertFalse(hasConfirmedScopedPatchChange("1.0", null, redditChange, setOf("Reddit")))
    }

    @Test
    fun `unrelated patch release does not update this app`() {
        assertFalse(hasConfirmedScopedPatchChange("1.0", "1.1", redditChange, setOf("Instagram")))
        assertFalse(hasConfirmedScopedPatchChange("1.1", "1.1", redditChange, setOf("Reddit")))
    }

    @Test
    fun `only newer app-scoped change is confirmed`() {
        assertTrue(hasConfirmedScopedPatchChange("1.0", "1.1", redditChange, setOf("Reddit")))
    }
    @Test fun `stable source id survives source display rename`() {
        val old = PatchedAppRecord.PatchedSourceSnapshot(
            sourceId = "immutable-id", sourceName = "Previous label", version = "2.2.0")
        assertTrue(matchHistoricalSourceId(old, listOf("immutable-id" to "New display label")) == "immutable-id")
    }

    @Test fun `a name collision cannot borrow another source identity`() {
        val old = PatchedAppRecord.PatchedSourceSnapshot(
            sourceId = "source-that-is-gone", sourceName = "Shared name", version = "2.2.0")
        assertTrue(matchHistoricalSourceId(old, listOf("other-id" to "Shared name")) == null)
        val legacy = old.copy(sourceId = "Shared name")
        assertTrue(matchHistoricalSourceId(legacy,
            listOf("one" to "Shared name", "two" to "Shared name")) == null)
    }

    @Test fun `only app scoped changes within selected release count`() {
        val changelog = listOf(
            ChangelogEntry("2.3.0-dev.5", null, "", mapOf("YouTube" to listOf("Some fix"))),
            ChangelogEntry("2.2.0", null, "", mapOf("YouTube" to listOf("Earlier fix"))),
        )
        assertTrue(assessScopedSourceChange("2.1.0", "2.2.0", changelog,
            listOf("YouTube")) == ScopedSourceChange.CHANGED)
        assertTrue(assessScopedSourceChange("2.2.0", "2.2.0", changelog,
            listOf("YouTube")) == ScopedSourceChange.NO_CHANGE)
        assertTrue(assessScopedSourceChange("2.2.0", "2.3.0-dev.5", changelog,
            listOf("Reddit")) == ScopedSourceChange.NO_CHANGE)
    }

    @Test fun `missing metadata and offline sources remain unknown`() {
        assertTrue(assessScopedSourceChange("2.1.0", null, null,
            listOf("YouTube")) == ScopedSourceChange.UNKNOWN)
        assertTrue(assessScopedSourceChange("2.1.0", "2.2.0", null,
            listOf("YouTube")) == ScopedSourceChange.UNKNOWN)
        assertTrue(assessScopedSourceChange("2.1.0", "2.2.0", emptyList(),
            listOf("YouTube"), unavailable = true) == ScopedSourceChange.UNKNOWN)
        assertTrue(assessScopedSourceChange("2.1.0", "2.2.0", emptyList(),
            emptyList()) == ScopedSourceChange.UNKNOWN)
    }
    @Test fun `update eligibility requires actual source patch compatibility`() {
        val src = listOf(PatchMetadata(
            name = "Example patch", compatiblePackages = listOf(
                CompatiblePackage(name = "org.example.app", versions = listOf("1.0")),
            ),
        ))
        assertTrue(sourceContainsCompatiblePackage(src, "org.example.app"))
        assertFalse(sourceContainsCompatiblePackage(src, "com.google.android.youtube"))
        assertFalse(sourceContainsCompatiblePackage(null, "org.example.app"))
    }
    @Test
    fun `grouped official patch scope has exact app attribution`() {
        val entries = listOf(ChangelogEntry("2.4.0", null, "", mapOf(
            "YouTube / YouTube Music - Force original audio" to listOf("Fix playback"),
        )))
        assertTrue(hasConfirmedScopedPatchChange("2.3.0", "2.4.0", entries, setOf("YouTube")))
        assertTrue(hasConfirmedScopedPatchChange("2.3.0", "2.4.0", entries, setOf("YouTube Music")))
        assertFalse(hasConfirmedScopedPatchChange("2.3.0", "2.4.0", entries, setOf("Reddit")))
    }

    @Test
    fun `patch source matching by package alone cannot prove recorded build eligibility`() {
        val patches = listOf(PatchMetadata(
            name = "Version-bound patch",
            compatiblePackages = listOf(CompatiblePackage(
                name = "com.example.app", versions = listOf("1.2"),
                versionBuildCodes = mapOf("1.2" to setOf(42)),
            )),
        ))
        fun record(version: String, code: Int? = 42) = PatchedAppRecord(
            packageName = "com.example.app", displayName = "Synthetic",
            apkVersion = version, apkVersionCode = code,
            inputApkPath = "/synthetic/input.apk", outputApkPath = "/synthetic/output.apk",
            patchedAt = 1L, patchedWithMorpheVersion = "synthetic",
        )
        assertTrue(sourceContainsCompatiblePackage(patches, "com.example.app"))
        assertTrue(sourceContainsCompatibleRecordedBuild(patches, record("1.2")))
        assertFalse(sourceContainsCompatibleRecordedBuild(patches, record("1.1")))
        assertFalse(sourceContainsCompatibleRecordedBuild(patches, record("1.2", 99)))
        assertFalse(sourceContainsCompatibleRecordedBuild(patches, record("1.2", null)))
        assertFalse(sourceContainsCompatibleRecordedBuild(patches, record("unknown")))
        assertFalse(sourceContainsCompatibleRecordedBuild(null, record("1.2")))
        assertFalse(sourceContainsCompatibleRecordedBuild(patches, record("1.2").copy(packageName="other")))
    }

    @Test
    fun `unrestricted and experimental version metadata retain positive proof`() {
        val patches = listOf(PatchMetadata(
            name = "Experimental",
            compatiblePackages = listOf(CompatiblePackage(
                name = "com.example.app", experimentalVersions = listOf("1.4"),
            )),
        ))
        fun record(ver: String) = PatchedAppRecord(
            packageName = "com.example.app", displayName = "Synthetic",
            apkVersion = ver, inputApkPath = "/synthetic/input.apk",
            outputApkPath = "/synthetic/output.apk",
            patchedAt = 1L, patchedWithMorpheVersion = "synthetic",
        )
        assertTrue(sourceContainsCompatibleRecordedBuild(patches, record("1.4")))
        assertFalse(sourceContainsCompatibleRecordedBuild(patches, record("1.2")))
    }

    @Test
    fun `no changes from an explicitly unused historical bundle can enter patch proof`() {
        val record = PatchedAppRecord(
            packageName = "com.example.app", displayName = "Synthetic",
            apkVersion = "1.2", inputApkPath = "/synthetic/input.apk",
            outputApkPath = "/synthetic/output.apk",
            patchedAt = 1L, patchedWithMorpheVersion = "synthetic",
            patchSelectionByBundle = mapOf("Unused" to emptySet(), "Selected" to setOf("one")),
            sourcesSnapshot = listOf(
                PatchedAppRecord.PatchedSourceSnapshot("id1", "Unused", "2.1"),
                PatchedAppRecord.PatchedSourceSnapshot("id2", "Selected", "2.1"),
                PatchedAppRecord.PatchedSourceSnapshot("id3", "Legacy", "2.1"),
            ),
        )
        assertTrue(recordedPatchSourcesInUse(record).map { it.sourceId } ==
            listOf("id2", "id3"))
    }
}
