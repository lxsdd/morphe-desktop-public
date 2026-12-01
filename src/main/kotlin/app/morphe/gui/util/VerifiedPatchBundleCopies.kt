package app.morphe.gui.util

import app.morphe.engine.util.FileChecksum
import java.io.File

/**
 * Copies the selected bundles into the exact immutable-by-ownership files used by
 * PatchBundleLoader. When supplied by Quick mode, every pre-run digest must
 * match those executed copies. A concurrently replaced source is rejected
 * before patching or publishing an APK, never logged as a different bundle.
 */
internal fun verifiedPatchBundleCopies(
    sourceFiles: List<File>,
    expectedDigests: List<String>? = null,
): List<File> {
    require(expectedDigests == null || expectedDigests.size == sourceFiles.size) {
        "Source evidence count does not match the selected patch bundles."
    }
    expectedDigests?.forEach { expected ->
        require(expected.matches(Regex("[a-fA-F0-9]{64}"))) {
            "Selected patch bundle has invalid source checksum evidence."
        }
    }

    val copies = mutableListOf<File>()
    try {
        sourceFiles.forEachIndexed { index, source ->
            require(source.isFile && source.length() > 0) {
                "Selected patch bundle is missing or empty: ${source.name}"
            }
            val copy = File.createTempFile("morphe-patches-", ".mpp")
            copies.add(copy)
            source.copyTo(copy, overwrite = true)
            if (copy.length() == 0L) {
                throw IllegalStateException("Selected patch bundle copied as empty: ${source.name}")
            }
            val expected = expectedDigests?.get(index)
            if (expected != null && !FileChecksum.sha256(copy).equals(expected, ignoreCase = true)) {
                throw IllegalStateException(
                    "Selected patch bundle changed after verification: ${source.name}. Retry source loading."
                )
            }
        }
        return copies
    } catch (e: Throwable) {
        copies.forEach { runCatching { it.delete() } }
        throw e
    }
}
