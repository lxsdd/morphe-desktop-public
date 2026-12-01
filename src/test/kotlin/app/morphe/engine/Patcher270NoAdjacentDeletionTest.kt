/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 2.7 split merge may fail on malformed inputs, but must never clean the
 * source APK's *parent* directory. Synthetic bad APK bytes, no devices.
 */
class Patcher270NoAdjacentDeletionTest {
    private val dir = Files.createTempDirectory("morphe-split-neighbour").toFile()

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    @Test
    fun `failed synthetic merge does not remove another directory beside input APK`() {
        val input = File(dir, "synthetic.apkm")
        ZipOutputStream(input.outputStream()).use { archive ->
            archive.putNextEntry(ZipEntry("base.apk"))
            archive.write(byteArrayOf(1, 2, 3, 4))
            archive.closeEntry()
        }
        // Exactly the old broad prefix for which the pre-2.7 Custom code
        // previously deleted any adjacent directory, whether owned or not.
        val legacyHash = "%08x".format(input.name.hashCode())
        val unrelatedDir = File(dir, "tmp_${legacyHash}-unrelated-user-folder")
        assertTrue(unrelatedDir.mkdirs())
        val sentinel = File(unrelatedDir, "keep-me.txt").also { it.writeText("untouched") }

        val started = mutableListOf<PatchEngine.PatchStep>()
        runCatching {
            runBlocking {
                PatchEngine.patch(
                    PatchEngine.Config(
                        inputApk = input,
                        outputApk = File(dir, "not-installed.apk"),
                        tempDir = File(dir, "dedicated-workspace"),
                        unsigned = true,
                        recordHistory = false,
                    )
                ) { event ->
                    if (event is PatchEvent.StepStarted) started += event.step
                }
            }
        }
        assertTrue(PatchEngine.PatchStep.MERGING_SPLITS in started)
        assertTrue(unrelatedDir.isDirectory, "Merge attempted to delete a source-adjacent folder")
        assertTrue(sentinel.isFile && sentinel.readText() == "untouched",
            "A failed merge must not delete unrelated source-directory data")
    }
}
