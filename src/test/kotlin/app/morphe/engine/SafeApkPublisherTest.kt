/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** No device, signer, APK parser or user files: only synthetic file operations. */
class SafeApkPublisherTest {
    private val root = Files.createTempDirectory("morphe-safe-publish").toFile()

    @AfterTest
    fun cleanup() { root.deleteRecursively() }

    private fun fixture(name: String, value: String): File =
        File(root, name).also { it.writeText(value) }

    private fun cfg(input: File, output: File, bundles: List<File> = emptyList()): PatchEngine.Config =
        PatchEngine.Config(
            inputApk = input,
            outputApk = output,
            patchFiles = bundles,
            unsigned = true,
            recordHistory = false,
        )

    @Test
    fun `new patched output publishes and leaves source unchanged`() {
        val original = fixture("original.apk", "original-source")
        val rebuilt = fixture("rebuilt.tmp", "signed-patched-bytes")
        val dest = File(root, "output/new.apk")
        SafeApkPublisher.prepare(cfg(original, dest), dest).publish(rebuilt)
        assertEquals("signed-patched-bytes", dest.readText())
        assertEquals("original-source", original.readText())
        assertEquals("signed-patched-bytes", rebuilt.readText())
        assertTrue(dest.parentFile.listFiles().orEmpty().none { it.name.startsWith(".morphe-publish-") })
    }

    @Test
    fun `unmodified previously generated output can be replaced`() {
        val original = fixture("original.apk", "original")
        val dest = fixture("patched.apk", "previous-valid-output")
        val rebuilt = fixture("rebuilt.tmp", "next-valid-output")
        SafeApkPublisher.prepare(cfg(original, dest), dest).publish(rebuilt)
        assertEquals("next-valid-output", dest.readText())
        assertEquals("original", original.readText())
    }

    @Test
    fun `same length same timestamp destination mutation aborts replacement`() {
        val original = fixture("original.apk", "original")
        val dest = fixture("patched.apk", "old1")
        val rebuilt = fixture("rebuilt.tmp", "next")
        val modified = Files.getLastModifiedTime(dest.toPath())
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest), dest)
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(rebuilt) {
                dest.writeText("old2")
                Files.setLastModifiedTime(dest.toPath(), modified)
            }
        }
        assertEquals("old2", dest.readText())
        assertTrue(root.listFiles().orEmpty().none { it.name.startsWith(".morphe-publish-") })
    }

    @Test
    fun `original mutation aborts without writing final output`() {
        val original = fixture("original.apk", "v001")
        val rebuilt = fixture("rebuilt.tmp", "patched")
        val dest = File(root, "output.apk")
        val modified = Files.getLastModifiedTime(original.toPath())
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest), dest)
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(rebuilt) {
                original.writeText("v002")
                Files.setLastModifiedTime(original.toPath(), modified)
            }
        }
        assertFalse(dest.exists())
        assertEquals("v002", original.readText())
    }

    @Test
    fun `selected patch bundle mutation aborts without corrupting existing output`() {
        val original = fixture("original.apk", "safe")
        val bundle = fixture("community.mpp", "mpp1")
        val dest = fixture("patched.apk", "previous")
        val rebuilt = fixture("rebuilt.tmp", "new-output")
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest, listOf(bundle)), dest)
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(rebuilt) { bundle.writeText("mpp2") }
        }
        assertEquals("previous", dest.readText())
    }

    @Test
    fun `output materializing after preflight is never silently overwritten`() {
        val original = fixture("original.apk", "source")
        val rebuilt = fixture("rebuilt.tmp", "next")
        val dest = File(root, "patched.apk")
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest), dest)
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(rebuilt) { dest.writeText("someone-else-created-this") }
        }
        assertEquals("someone-else-created-this", dest.readText())
    }

    @Test
    fun `output symlink inserted after preflight cannot replace original`() {
        val original = fixture("original.apk", "original")
        val rebuilt = fixture("rebuilt.tmp", "patched")
        val dest = File(root, "patched.apk")
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest), dest)
        var linked = false
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(rebuilt) {
                linked = runCatching { Files.createSymbolicLink(dest.toPath(), original.toPath()); true }
                    .getOrElse { dest.writeText("conflict"); false }
            }
        }
        assertEquals("original", original.readText())
        if (linked) assertTrue(Files.isSymbolicLink(dest.toPath()))
    }

    @Test
    fun `output hardlink inserted after preflight is refused`() {
        val original = fixture("original.apk", "original")
        val rebuilt = fixture("rebuilt.tmp", "patched")
        val dest = File(root, "patched.apk")
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest), dest)
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(rebuilt) {
                runCatching { Files.createLink(dest.toPath(), original.toPath()) }
                    .onFailure { dest.writeText("conflict") }
            }
        }
        assertEquals("original", original.readText())
    }

    @Test
    fun `existing output is preserved if rebuilt file is missing`() {
        val original = fixture("original.apk", "original")
        val dest = fixture("patched.apk", "previous")
        val checkpoint = SafeApkPublisher.prepare(cfg(original, dest), dest)
        assertFailsWith<java.io.IOException> {
            checkpoint.publish(File(root, "missing-rebuilt.apk"))
        }
        assertContentEquals("previous".toByteArray(), dest.readBytes())
    }
}
