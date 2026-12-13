/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.apk

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** In-memory/synthetic archive entries: no real APKs, filesystem targets or devices. */
class SplitBundleArchiveGuardTest {
    private val root = Files.createTempDirectory("morphe-split-zip-guard").toFile()
    private val file = File(root, "synthetic.apkm")

    @AfterTest
    fun cleanup() { root.deleteRecursively() }

    private fun archive(vararg names: String) {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                if (!name.endsWith('/')) zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }
    }

    @Test
    fun normalBundleWithDirectoryAndSplitsPasses() {
        archive("manifest.json", "splits/", "base.apk", "splits/config.arm64_v8a.apk")
        SplitBundleArchiveGuard.validate(file)
    }

    @Test
    fun traversalAndAbsoluteAndWindowsPathsAreRejectedBeforeMerger() {
        for (name in listOf(
            "../escape.apk", "splits/../../escape.apk", "/absolute.apk",
            "C:/escape.apk", "splits\\escape.apk", "splits//escape.apk",
            "splits/./escape.apk", "splits/../escape.apk",
            "splits/drive:escape.apk", "splits/escape. ",
        )) {
            archive("base.apk", name)
            assertFailsWith<IllegalArgumentException> {
                SplitBundleArchiveGuard.validate(file)
            }
        }
    }

    @Test
    fun caseCollidingPathsCannotBeExtractedTwiceOnWindows() {
        archive("base.apk", "SPLITS/Config.APK", "splits/config.apk")
        assertFailsWith<IllegalArgumentException> { SplitBundleArchiveGuard.validate(file) }
    }

    @Test
    fun nonZipBundleFailsWithoutCreatingAnyExtractedFile() {
        file.writeText("invalid archive")
        assertFailsWith<java.util.zip.ZipException> { SplitBundleArchiveGuard.validate(file) }
    }
}
