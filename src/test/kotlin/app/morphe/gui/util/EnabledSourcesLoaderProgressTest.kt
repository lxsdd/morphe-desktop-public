package app.morphe.gui.util

import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import java.io.File
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Actual resolver -> progress callback on nonexisting local fixtures, no user data. */
class EnabledSourcesLoaderProgressTest {
    @TempDir lateinit var root: File

    @Test fun everySourceCompletesResolutionEvenWhenBothSourcesAreUnavailable() = runBlocking {
        val sources = listOf("a", "b").map { id ->
            PatchSource(
                id = id,
                name = "Missing source $id",
                type = PatchSourceType.LOCAL,
                filePath = File(root, "$id-not-present.mpp").absolutePath,
            ) to null
        }
        val events = Collections.synchronizedList(mutableListOf<EnabledSourcesLoader.SourceLoadProgress>())
        val result = EnabledSourcesLoader.loadAll(
            enabled = sources,
            onSourceProgress = { events.add(it) },
        )
        assertFalse(result.anyLoaded)
        assertEquals(2, result.resolved.size)
        assertTrue(result.resolved.all { it.error != null })
        assertTrue(events.any { it.completed == 0 && it.total == 2 })
        assertTrue(events.any { it.completed == 2 && it.total == 2 && it.activeSource == null })
        assertTrue(events.all { it.completed in 0..2 && it.total == 2 })
        assertTrue(events.zipWithNext().all { (a, b) -> a.completed <= b.completed })
    }

    @Test fun disabledSourceSetNeverStartsOrClaimsACompletedUpdate() = runBlocking {
        val events = mutableListOf<EnabledSourcesLoader.SourceLoadProgress>()
        val result = EnabledSourcesLoader.loadAll(
            enabled = emptyList(),
            onSourceProgress = { events.add(it) },
        )
        assertFalse(result.anyLoaded)
        assertTrue(result.resolved.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test fun parallelDownloadsHaveStableSourceAndMonotonicOverallProgress() {
        val sources = listOf("a", "b").map { id ->
            PatchSource(id = id, name = id, type = PatchSourceType.LOCAL, filePath = "unused")
        }
        val events = mutableListOf<EnabledSourcesLoader.SourceLoadProgress>()
        val downloads = mutableListOf<Pair<String, Float>>()
        val tracker = EnabledSourcesLoader.ProgressTracker(sources, { events.add(it) }) { name, pct ->
            downloads.add(name to pct)
        }
        tracker.start()
        tracker.download(1, 0.5f)
        tracker.download(0, 0.5f)
        tracker.download(1, 0.25f) // retry must not move progress backwards
        tracker.download(1, Float.NaN)
        tracker.download(1, 2f)
        tracker.finish(0)
        tracker.download(0, 0.1f) // stale callback after completion
        tracker.finish(0) // duplicate completion
        tracker.finish(1)
        assertEquals(listOf(0, 0, 0, 0, 1, 2), events.map { it.completed })
        assertEquals(listOf("a", "a", "a", "a", "b", null), events.map { it.activeSource?.id })
        assertEquals(listOf(0.25f, 0.5f, 0.5f, 0.75f), events.mapNotNull { it.downloadFraction })
        assertEquals(listOf("b", "b", "b", "b"), downloads.map { it.first })
        assertEquals(listOf(0.25f, 0.5f, 0.5f, 0.75f), downloads.map { it.second })
    }

    @Test fun cachedCompletionAndLateDownloadDoNotResetTheAggregate() {
        val sources = listOf("cached", "remote").map { id ->
            PatchSource(id = id, name = id, type = PatchSourceType.LOCAL, filePath = "unused")
        }
        val events = mutableListOf<EnabledSourcesLoader.SourceLoadProgress>()
        val tracker = EnabledSourcesLoader.ProgressTracker(sources, { events.add(it) }, null)
        tracker.start()
        tracker.finish(0)
        tracker.download(1, 0f)
        tracker.download(1, 0.5f)
        tracker.finish(1, publish = false) // cancellation must not notify a stale consumer
        tracker.download(1, 1f)
        assertEquals(listOf(0.5f, 0.75f), events.mapNotNull { it.downloadFraction })
        assertEquals(listOf(0, 1, 1, 1), events.map { it.completed })
    }

    @Test fun downloadedBytesDoNotClaimResolutionCompletedOrDropTheBar() {
        val sources = listOf(PatchSource(id = "a", name = "a", type = PatchSourceType.LOCAL, filePath = "unused"))
        val events = mutableListOf<EnabledSourcesLoader.SourceLoadProgress>()
        val tracker = EnabledSourcesLoader.ProgressTracker(sources, { events.add(it) }, null)
        tracker.start()
        tracker.download(0, 0.9f)
        tracker.download(0, 1f)
        assertEquals(0, events.last().completed)
        assertEquals(0.999f, events.last().downloadFraction)
        tracker.finish(0)
        assertEquals(1, events.last().completed)
        assertEquals(null, events.last().downloadFraction)
    }
}
