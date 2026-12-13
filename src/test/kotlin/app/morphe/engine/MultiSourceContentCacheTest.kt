/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MultiSourceContentCacheTest {
    private val root = Files.createTempDirectory("morphe-patch-content-cache").toFile()
    private val bundle = root.resolve("source.mpp")

    @AfterTest
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun sameSizeAndModificationTimeCannotConcealReplacedBundleBytes() {
        bundle.writeText("first-bytes")
        val stamp = bundle.lastModified()
        val first = MultiSourceLoader.contentFingerprint(bundle)
        bundle.writeText("other-bytes")
        assertTrue(bundle.setLastModified(stamp))
        val second = MultiSourceLoader.contentFingerprint(bundle)
        assertNotEquals(first, second)
        assertEquals(first.substringBeforeLast(':'), second.substringBeforeLast(':'))
    }

    @Test
    fun absentBundleCannotReturnCachedMetadata() {
        assertNull(MultiSourceLoader.cachedMetadata(bundle))
        bundle.writeText("arbitrary bytes")
        val first = MultiSourceLoader.contentFingerprint(bundle)
        bundle.delete()
        assertNull(MultiSourceLoader.cachedMetadata(bundle))
        bundle.writeText("arbitrary bytes")
        assertEquals(first, MultiSourceLoader.contentFingerprint(bundle))
    }

    @Test
    fun emptySuccessfulBundleHasNoSyntheticUpdates() {
        val source = MultiSourceLoader.LoadedSource(
            sourceId = "test-source",
            sourceName = "test",
            patches = emptySet(),
        )
        assertTrue(MultiSourceLoader.metadataOf(source).isEmpty())
    }
}
