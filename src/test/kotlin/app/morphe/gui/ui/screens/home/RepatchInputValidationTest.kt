package app.morphe.gui.ui.screens.home

import app.morphe.engine.patches.PatchResolver
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.util.EnabledSourcesLoader
import java.io.File
import java.nio.file.Files
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RepatchInputValidationTest {
    private val dir = Files.createTempDirectory("morphe-repatch-provenance").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    private fun bundle(fileName: String, version: String? = null): File {
        val file = File(dir, fileName)
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            if (version != null) mainAttributes.putValue("Version", version)
        }
        JarOutputStream(file.outputStream(), manifest).use { }
        return file
    }

    private fun source(id: String, name: String, path: String? = null) =
        PatchSource(
            id = id, name = name,
            type = if (path == null) PatchSourceType.GITHUB else PatchSourceType.LOCAL,
            filePath = path,
        )

    private fun loaded(source: PatchSource, file: File, version: String) =
        EnabledSourcesLoader.ResolvedSource(
            source = source, patchFile = file, resolvedVersion = version,
            channel = PatchResolver.Channel.STABLE,
        )
    @Test
    fun newlySelectedApkVersionSupersedesOldHistory() {
        val actual = verifiedRepatchVersion(
            expectedPackage = "com.example.social",
            inspectedPackage = "com.example.social",
            inspectedVersion = "447.0.0.55.81",
        )
        assertEquals("447.0.0.55.81", actual)
    }

    @Test
    fun wrongPackageIsRejectedInsteadOfPatchingAnotherApp() {
        assertFailsWith<IllegalArgumentException> {
            verifiedRepatchVersion("com.example.social", "com.example.other", "447.0")
        }
    }

    @Test
    fun unverifiedOrEmptyVersionIsRejectedRatherThanReusingHistory() {
        for (version in listOf(null, "", " ", "unknown", "UNKNOWN")) {
            assertFailsWith<IllegalArgumentException> {
                verifiedRepatchVersion("com.example.social", "com.example.social", version)
            }
        }
    }
    @Test
    fun `actual manifest and matched loaded source win over misleading bundle filename`() {
        val patchFile = bundle("old-patches-0.1.0.mpp", "1.23.1")
        val verified = source("doom-id", "Doom's Morphe Patches")
        val result = captureRepatchSourceSnapshot(
            patchFile, listOf(loaded(verified, patchFile, "1.23.1")),
            listOf(verified), "Wrong candidate name",
        )
        assertEquals("doom-id", result.sourceId)
        assertEquals("Doom's Morphe Patches", result.sourceName)
        assertEquals("1.23.1", result.version)
        assertEquals(64, assertNotNull(result.artifactSha256).length)
    }

    @Test
    fun `two bundles never share a forced source name or borrowed history version`() {
        val first = bundle("first-1.0.0.mpp", "1.23.1")
        val second = bundle("second-1.0.0.mpp", "1.47.0")
        val a = source("doom", "Doom's Morphe Patches")
        val b = source("hoodles", "Hoodles Morphe Patches")
        val known = listOf(loaded(a, first, "1.23.1"), loaded(b, second, "1.47.0"))
        val snapshots = listOf(first, second).map {
            captureRepatchSourceSnapshot(it, known, listOf(a,b), a.name)
        }
        assertEquals(listOf("doom", "hoodles"), snapshots.map { it.sourceId })
        assertEquals(listOf("1.23.1", "1.47.0"), snapshots.map { it.version })
    }

    @Test
    fun `unknown file cannot steal configured source identity by display name`() {
        val untracked = bundle("doom-patches-9.9.9.mpp", "2.0.0")
        val real = source("doom", "Doom's Morphe Patches")
        val record = captureRepatchSourceSnapshot(untracked, emptyList(), listOf(real), real.name)
        assertTrue(record.sourceId.startsWith("unverified-bundle-"))
        assertEquals("2.0.0", record.version)
        assertEquals(real.name, record.sourceName)
    }

    @Test
    fun `missing version is unknown rather than reused from filename or old history`() {
        val untracked = bundle("old-patches-9.9.9.mpp")
        val record = captureRepatchSourceSnapshot(untracked, emptyList(), emptyList(), "Old name")
        assertEquals("unknown", record.version)
        assertTrue(record.sourceId.startsWith("unverified-bundle-"))
    }

    @Test
    fun `disagreement between bundle and resolver must not produce confirmed identity`() {
        val file = bundle("updated.mpp", "2.0.0")
        val real = source("live", "Live source")
        val snapshot = captureRepatchSourceSnapshot(
            file, listOf(loaded(real, file, "1.9.0")), listOf(real), real.name,
        )
        assertTrue(snapshot.sourceId.startsWith("unverified-bundle-"))
        assertEquals("2.0.0", snapshot.version)
    }

    @Test
    fun `local fallback cannot override conflicting loaded source version`() {
        val file = bundle("configured-local.mpp", "2.0.0")
        val local = source("local-id", "Local", file.absolutePath)
        val snapshot = captureRepatchSourceSnapshot(
            file, listOf(loaded(local, file, "1.0.0")), listOf(local), local.name,
        )
        assertTrue(snapshot.sourceId.startsWith("unverified-bundle-"))
        assertEquals("2.0.0", snapshot.version)
    }

    @Test
    fun `configured local file is identifiable by bytes and path not a fake filename`() {
        val file = bundle("local-unversioned.mpp", "3.2.1")
        val local = source("local-id", "My local bundle", file.absolutePath)
        val snapshot = captureRepatchSourceSnapshot(file, emptyList(), listOf(local), "Other")
        assertEquals("local-id", snapshot.sourceId)
        assertEquals("3.2.1", snapshot.version)
    }

    @Test
    fun `missing or empty patch file is rejected before recording provenance`() {
        val empty = File(dir, "empty-1.2.3.mpp").apply { writeBytes(byteArrayOf()) }
        assertFailsWith<IllegalArgumentException> {
            captureRepatchSourceSnapshot(empty, emptyList(), emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            captureRepatchSourceSnapshot(File(dir, "missing.mpp"), emptyList(), emptyList())
        }
    }

    @Test
    fun `selected run source list ignores unrelated cached sources`() {
        val selected = bundle("selected-0.1.0.mpp", "4.1.2")
        val unrelated = bundle("unrelated-8.8.8.mpp", "8.8.8")
        val selectedSource = source("selected-id", "Selected")
        val otherSource = source("other-id", "Other")
        val available = listOf(
            loaded(selectedSource, selected, "4.1.2"),
            loaded(otherSource, unrelated, "8.8.8"),
        )
        val history = capturePatchRunSourceSnapshots(
            listOf(selected), available, listOf(selectedSource, otherSource),
        )
        assertEquals(1, history.size)
        assertEquals("selected-id", history.single().sourceId)
        assertEquals("4.1.2", history.single().version)
        assertEquals(64, assertNotNull(history.single().artifactSha256).length)
    }

    @Test
    fun `quick run never borrows identity of another bundle with matching name`() {
        val selected = bundle("misleading-name-1.0.0.mpp", "2.0.0")
        val unrelated = bundle("real-name.mpp", "1.0.0")
        val named = source("source-id", "Identical display name")
        val snapshots = capturePatchRunSourceSnapshots(
            listOf(selected),
            listOf(loaded(named, unrelated, "1.0.0")),
            listOf(named),
        )
        assertTrue(snapshots.single().sourceId.startsWith("unverified-bundle-"))
        assertEquals("2.0.0", snapshots.single().version)
    }

    @Test
    fun `expert rerun retains verified source identity only for unchanged exact bytes`() {
        val file = bundle("current.mpp", "4.5.0")
        val verified = source("official-id", "Verified remote source")
        val previous = captureRepatchSourceSnapshot(
            file, listOf(loaded(verified, file, "4.5.0")), listOf(verified),
        )
        val recaptured = captureRepatchSourceSnapshot(file, emptyList(), listOf(verified))
        assertTrue(recaptured.sourceId.startsWith("unverified-bundle-"))
        val retained = retainVerifiedSourceIdentityOnUnchangedBytes(recaptured, previous)
        assertEquals("official-id", retained.sourceId)
        assertEquals("Verified remote source", retained.sourceName)

        file.writeText("a changed bundle with the same filename and version label")
        val changed = captureRepatchSourceSnapshot(file, emptyList(), listOf(verified))
        assertTrue(retainVerifiedSourceIdentityOnUnchangedBytes(changed, previous)
            .sourceId.startsWith("unverified-bundle-"))
        assertTrue(retainVerifiedSourceIdentityOnUnchangedBytes(
            recaptured.copy(version = "4.6.0"), previous,
        ).sourceId.startsWith("unverified-bundle-"))
        assertTrue(retainVerifiedSourceIdentityOnUnchangedBytes(
            recaptured, previous.copy(artifactSha256 = null),
        ).sourceId.startsWith("unverified-bundle-"))
        assertTrue(retainVerifiedSourceIdentityOnUnchangedBytes(
            recaptured, previous.copy(sourceId = "unverified-bundle-digest"),
        ).sourceId.startsWith("unverified-bundle-"))
    }

    @Test
    fun `quick history rejects empty selected patch set`() {
        assertFailsWith<IllegalArgumentException> {
            capturePatchRunSourceSnapshots(emptyList(), emptyList(), emptyList())
        }
    }

}
