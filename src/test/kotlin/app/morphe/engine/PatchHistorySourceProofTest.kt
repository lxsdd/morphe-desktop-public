package app.morphe.engine

import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.util.FileChecksum
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatchHistorySourceProofTest {
    private val dir = Files.createTempDirectory("morphe-engine-source-proof").toFile()
    @AfterTest fun cleanup() { dir.deleteRecursively() }

    private fun bundle(name: String, data: String): File =
        File(dir, name).apply { writeText(data) }
    private fun snapshot(file: File) = PatchedAppRecord.PatchedSourceSnapshot(
        sourceId = "test-source", sourceName = "Test", version = "1.0",
        artifactSha256 = FileChecksum.sha256(file),
    )

    @Test fun `verified sources bind one-to-one to actually selected bundles`() {
        val first = bundle("first.mpp", "first source bytes")
        val second = bundle("second.mpp", "second source bytes")
        assertNull(verifyHistorySourceInputs(listOf(first, second), listOf(snapshot(first), snapshot(second))))
        assertNotNull(verifyHistorySourceInputs(listOf(first, second), listOf(snapshot(first))))
        assertNotNull(verifyHistorySourceInputs(listOf(first, second), listOf(snapshot(second), snapshot(first))))
    }

    @Test fun `mutated bundle fails before APK publication with old history proof`() {
        val selected = bundle("selected.mpp", "original verified bytes")
        val frozen = snapshot(selected)
        selected.writeText("a changed release")
        assertTrue(verifyHistorySourceInputs(listOf(selected), listOf(frozen)).orEmpty().contains("changed"))
    }

    @Test fun `future unknown and missing bundle proofs cannot imply verification`() {
        val selected = bundle("missing-proof.mpp", "bytes")
        val legacy = snapshot(selected).copy(artifactSha256 = null)
        assertTrue(verifyHistorySourceInputs(listOf(selected), listOf(legacy)).orEmpty().contains("incomplete"))
        assertNull(verifyHistorySourceInputs(listOf(selected), emptyList()))
        selected.delete()
        assertNotNull(verifyHistorySourceInputs(listOf(selected), listOf(legacy.copy(artifactSha256 = "a".repeat(64)))))
    }

    @Test fun `history persist failure is not a successful recorded patch`() {
        val error = "APK saved, but history writer is locked"
        assertEquals(
            PatchHistoryCompletion(false, error),
            patchHistoryCompletion(true, true, false, error),
        )
        assertEquals(
            PatchHistoryCompletion(false, "Patched APK saved, but the verified patch history was not persisted."),
            patchHistoryCompletion(true, true, false, null),
        )
        assertEquals(PatchHistoryCompletion(true, null), patchHistoryCompletion(true, true, true, null))
        assertEquals(PatchHistoryCompletion(true, null), patchHistoryCompletion(true, false, false, null))
        assertEquals(PatchHistoryCompletion(false, null), patchHistoryCompletion(false, true, false, null))
    }

    @Test fun `even partial history persistence warnings block successful completion`() {
        assertTrue(!patchHistoryCompletion(true, true, true, "history follow-up failed").success)
    }
}
