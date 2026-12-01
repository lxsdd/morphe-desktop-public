package app.morphe.gui.util

import app.morphe.engine.util.FileChecksum
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VerifiedPatchBundleCopiesTest {
    private val dir = Files.createTempDirectory("morphe-verified-mpp-copy").toFile()

    @AfterTest fun cleanup() { dir.deleteRecursively() }

    private fun bundle(name: String, data: String): File =
        File(dir, name).apply { writeText(data) }

    @Test fun `copy matches exact preflight digest and survives source replacement`() {
        val original = bundle("patches.mpp", "verified original source")
        val expected = FileChecksum.sha256(original)
        val copies = verifiedPatchBundleCopies(listOf(original), listOf(expected))
        try {
            assertEquals(expected, FileChecksum.sha256(copies.single()))
            original.writeText("a newer patch release")
            assertEquals(expected, FileChecksum.sha256(copies.single()))
        } finally {
            copies.forEach { it.delete() }
        }
    }

    @Test fun `source replaced between preflight and copying fails closed`() {
        val original = bundle("patches.mpp", "original bytes")
        val before = FileChecksum.sha256(original)
        original.writeText("replacement bytes")
        val error = assertFailsWith<IllegalStateException> {
            verifiedPatchBundleCopies(listOf(original), listOf(before))
        }
        assertTrue(error.message.orEmpty().contains("changed after verification"))
    }

    @Test fun `wrong order or mismatched count cannot borrow another digest`() {
        val first = bundle("first.mpp", "first source")
        val second = bundle("second.mpp", "second source")
        assertFailsWith<IllegalStateException> {
            verifiedPatchBundleCopies(
                listOf(first, second),
                listOf(FileChecksum.sha256(second), FileChecksum.sha256(first)),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            verifiedPatchBundleCopies(listOf(first, second), listOf(FileChecksum.sha256(first)))
        }
    }

    @Test fun `no source proof retains legacy explicit patching behavior`() {
        val source = bundle("local.mpp", "legitimate standalone local file")
        val copies = verifiedPatchBundleCopies(listOf(source))
        try { assertEquals(FileChecksum.sha256(source), FileChecksum.sha256(copies.single())) }
        finally { copies.forEach { it.delete() } }
    }

    @Test fun `bad digest and empty source cannot produce executable copy`() {
        val source = bundle("bad.mpp", "")
        assertFailsWith<IllegalArgumentException> {
            verifiedPatchBundleCopies(listOf(source), listOf("incorrect"))
        }
        assertFailsWith<IllegalArgumentException> {
            verifiedPatchBundleCopies(listOf(source))
        }
    }
}
