/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

import app.morphe.patcher.apk.ApkUtils
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic file-only regression: never modify an original APK, bundle, options or signer. */
class PatchOutputPathGuardTest {
    private val dir = Files.createTempDirectory("morphe-output-guard").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    private fun fixture(name: String): File =
        File(dir, name).also { it.writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }

    private fun config(input: File, output: File): PatchEngine.Config =
        PatchEngine.Config(
            inputApk = input,
            outputApk = output,
            unsigned = true,
            recordHistory = false,
            tempDir = File(dir, "scratch"),
        )

    @Test
    fun `engine rejects original as output before creating a patch workspace`() = runBlocking {
        val original = fixture("user-original.apk")
        val bytes = original.readBytes()
        val result = PatchEngine.patch(config(original, original))
        assertFalse(result.success)
        assertTrue(result.failureReason.orEmpty().contains("original APK input"))
        assertContentEquals(bytes, original.readBytes())
        assertFalse(File(dir, "scratch").exists(), "No patch workspace may be created")
    }

    @Test
    fun `canonical relative aliases and hardlinks cannot replace the original`() {
        val original = fixture("original.apk")
        val disguised = File(dir, "uncreated/../original.apk")
        assertNotNull(PatchEngine.outputDestinationConflict(config(original, disguised), disguised, File(dir, "vault")))
        val linked = File(dir, "linked-output.apk")
        val hardlink = runCatching { Files.createLink(linked.toPath(), original.toPath()) }.getOrNull()
        if (hardlink != null) {
            assertTrue(PatchEngine.outputDestinationConflict(config(original, linked), linked, File(dir, "vault"))
                .orEmpty().contains("original APK input"))
            assertContentEquals(original.readBytes(), linked.readBytes())
        }
    }

    @Test
    fun `symlink output is rejected without following or replacing it`() {
        val original = fixture("original.apk")
        val target = fixture("unrelated-existing.apk")
        val alias = File(dir, "symlink-output.apk")
        val link = runCatching { Files.createSymbolicLink(alias.toPath(), target.toPath()) }.getOrNull()
        if (link != null) {
            val conflict = PatchEngine.outputDestinationConflict(config(original, alias), alias, File(dir, "vault"))
            assertTrue(conflict.orEmpty().contains("symbolic link"))
            assertTrue(Files.isSymbolicLink(alias.toPath()))
            assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), target.readBytes())
        }
    }

    @Test
    fun `bundle options and custom signer cannot be selected as APK output`() {
        val original = fixture("source.apk")
        val bundle = fixture("selected.mpp")
        val options = fixture("patch-options.json")
        val signer = fixture("owner-signing.jks")
        val scope = PatchEngine.BundleScope(bundle)
        val signing = ApkUtils.KeyStoreDetails(
            keyStore = signer,
            keyStorePassword = null,
            alias = "Morphe",
            password = "",
        )
        val settings = PatchEngine.Config(
            inputApk = original,
            bundleScopes = listOf(scope),
            optionsFile = options,
            keystoreDetails = signing,
            unsigned = true,
            recordHistory = false,
        )
        for (protected in listOf(bundle, options, signer)) {
            val conflict = PatchEngine.outputDestinationConflict(settings, protected, File(dir, "vault"))
            assertNotNull(conflict, "Protected input ${protected.name} was not refused")
            assertContentEquals(byteArrayOf(1, 2, 3, 4, 5), protected.readBytes())
        }
    }

    @Test
    fun `retained originals vault is never a patched output destination`() {
        val original = fixture("source.apk")
        val vault = File(dir, "retained").also { it.mkdirs() }
        val destination = File(vault, "new-output.apk")
        val conflict = PatchEngine.outputDestinationConflict(config(original, destination), destination, vault)
        assertTrue(conflict.orEmpty().contains("retained-original store"))
        assertFalse(destination.exists())
    }

    @Test
    fun `distinct normal output paths remain allowed including explicit replacements`() {
        val original = fixture("source.apk")
        val output = File(dir, "patched.apk")
        assertNull(PatchEngine.outputDestinationConflict(config(original, output), output, File(dir, "vault")))
        output.writeText("old patched output")
        assertNull(PatchEngine.outputDestinationConflict(config(original, output), output, File(dir, "vault")))
    }
}
