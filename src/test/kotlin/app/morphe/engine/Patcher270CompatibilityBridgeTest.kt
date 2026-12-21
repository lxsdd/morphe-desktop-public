/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

import app.morphe.patcher.patch.PatchBundleManifest
import java.io.File
import java.nio.file.Files
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.JarEntry
import java.util.jar.Manifest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic source manifest probes; no real user APK, signer, keystore or device. */
class Patcher270CompatibilityBridgeTest {
    private val dir = Files.createTempDirectory("morphe-patcher270-bridge").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    private fun bundle(name: String, patcher: String): File {
        val result = File(dir, name)
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes.putValue("Patcher-Version", patcher)
            mainAttributes.putValue("Name", "Synthetic only")
        }
        JarOutputStream(result.outputStream(), manifest).use { }
        return result
    }

    @Test
    fun `native patcher manifest and existing compatibility gate agree for 291 stable`() {
        assertEquals("2.9.1", PatcherCompatibility.currentPatcherVersion)
        val mpp = bundle("same-or-older.mpp", "2.9.0")
        val parsed = assertNotNull(PatchBundleManifest.of(mpp))
        assertEquals("2.9.0", parsed.patcherVersion)
        assertFalse(parsed.requiresNewerPatcher(PatcherCompatibility.currentPatcherVersion))
        assertEquals(parsed.patcherVersion, PatcherCompatibility.requiredPatcherVersion(mpp))
        assertNull(PatcherCompatibility.incompatibilityMessage(mpp))
    }

    @Test
    fun `newer signed-patcher requirement remains blocked before any loading`() {
        val mpp = bundle("requires-newer.mpp", "3.0.0")
        val parsed = assertNotNull(PatchBundleManifest.of(mpp))
        assertTrue(parsed.requiresNewerPatcher(PatcherCompatibility.currentPatcherVersion))
        val message = assertNotNull(PatcherCompatibility.incompatibilityMessage(mpp))
        assertTrue(message.contains("3.0.0"))
        assertTrue(message.contains("2.9.1"))
    }

    @Test
    fun `stable engine accepts equal and older requirements and rejects newer ones`() {
        val current = "2.9.1"
        assertEquals(current, PatcherCompatibility.currentPatcherVersion)
        for (requirement in listOf("2.9.0", "2.9.1-dev.5", "2.9.1-dev.8", "2.9.1-dev.9", "2.9.1")) {
            assertFalse(PatcherCompatibility.isIncompatiblePatcherVersion(requirement, current))
            val mpp = bundle("accepts-$requirement.mpp", requirement)
            assertEquals(requirement, PatcherCompatibility.requiredPatcherVersion(mpp))
            assertFalse(assertNotNull(PatchBundleManifest.of(mpp)).requiresNewerPatcher(current))
            assertNull(PatcherCompatibility.incompatibilityMessage(mpp))
        }
        for (requirement in listOf("2.9.2-dev.1", "2.9.2", "3.0.0")) {
            assertTrue(PatcherCompatibility.isIncompatiblePatcherVersion(requirement, current))
            val mpp = bundle("requires-$requirement.mpp", requirement)
            assertEquals(requirement, PatcherCompatibility.requiredPatcherVersion(mpp))
            assertTrue(assertNotNull(PatchBundleManifest.of(mpp)).requiresNewerPatcher(current))
            assertNotNull(PatcherCompatibility.incompatibilityMessage(mpp))
        }
    }

    @Test
    fun `legacy version remains permitted but is not incorrectly trusted`() {
        val mpp = bundle("legacy.mpp", "1.8.0")
        assertFalse(assertNotNull(PatchBundleManifest.of(mpp)).requiresNewerPatcher(PatcherCompatibility.currentPatcherVersion))
        assertNull(PatcherCompatibility.incompatibilityMessage(mpp))
        // Trust remains separately gated by PatchBundleSignature / configured source identity.
    }

    private fun rawManifestBundle(name: String, contents: String): File {
        val result = File(dir, name)
        JarOutputStream(result.outputStream()).use { jar ->
            jar.putNextEntry(JarEntry("META-INF/MANIFEST.MF"))
            jar.write(contents.toByteArray(Charsets.UTF_8))
            jar.closeEntry()
        }
        return result
    }

    @Test
    fun `folded manifest requirement is evaluated as one version`() {
        val mpp = rawManifestBundle("folded.mpp", "Manifest-Version: 1.0\r\nPatcher-Version: 2.9.\r\n 2\r\n\r\n")
        assertEquals("2.9.2", PatcherCompatibility.requiredPatcherVersion(mpp))
        assertTrue(assertNotNull(PatchBundleManifest.of(mpp)).requiresNewerPatcher(PatcherCompatibility.currentPatcherVersion))
        assertNotNull(PatcherCompatibility.incompatibilityMessage(mpp))
    }

    @Test
    fun `entry-specific version must not be interpreted as bundle requirement`() {
        val mpp = rawManifestBundle("entry-only.mpp", "Manifest-Version: 1.0\r\n\r\nName: example.class\r\nPatcher-Version: 99.0.0\r\n\r\n")
        assertNull(PatcherCompatibility.requiredPatcherVersion(mpp))
        assertFalse(assertNotNull(PatchBundleManifest.of(mpp)).requiresNewerPatcher(PatcherCompatibility.currentPatcherVersion))
        assertNull(PatcherCompatibility.incompatibilityMessage(mpp))
    }

    @Test
    fun `unknown malformed and build metadata follow native semantics`() {
        for (requirement in listOf("unknown", "2.10", "2.9.1+build.99", "v2.9.1", "na")) {
            val mpp = bundle("native-$requirement.mpp", requirement)
            val native = assertNotNull(PatchBundleManifest.of(mpp))
            assertFalse(native.requiresNewerPatcher(PatcherCompatibility.currentPatcherVersion))
            assertNull(PatcherCompatibility.incompatibilityMessage(mpp))
        }
        val invalid = File(dir, "invalid.mpp").also { it.writeText("not a jar") }
        assertNull(PatcherCompatibility.requiredPatcherVersion(invalid))
        assertNull(PatcherCompatibility.incompatibilityMessage(invalid))
        // These are not trust or loadability decisions; actual loader and signer guards still apply.
    }
}
