package app.morphe.gui.data.repository

import app.morphe.engine.patches.RemotePatchSourceFactory
import app.morphe.gui.data.model.AppConfig
import app.morphe.gui.data.model.DEFAULT_PATCH_SOURCE
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

/** Actual manager operations with an in-memory config seam, never the owner's config.json. */
class PatchSourceManagerLifecycleTest {
    private fun source(id: String, repo: String) = PatchSource(
        id = id, name = id, type = PatchSourceType.GITHUB,
        url = "https://github.com/$repo"
    )

    /** Only production persistence methods are replaced; the real manager is exercised. */
    private class InMemoryConfig(initial: AppConfig) : ConfigRepository() {
        var config: AppConfig = initial
        var suppressUpdates: Boolean = false

        override suspend fun loadConfig(): AppConfig = config

        override suspend fun updatePatchSource(updated: PatchSource) {
            if (suppressUpdates) return
            val previous = config.patchSource.firstOrNull { it.id == updated.id } ?: return
            val persisted = if (previous.deletable) updated
                else previous.copy(usePreRelease = updated.usePreRelease)
            config = config.copy(patchSource = config.patchSource.map {
                if (it.id == updated.id) persisted else it
            })
        }

        override suspend fun removePatchSource(id: String) {
            val previous = config.patchSource.firstOrNull { it.id == id } ?: return
            if (!previous.deletable) return
            config = config.copy(
                patchSource = config.patchSource.filterNot { it.id == id },
                activePatchSourceId = if (config.activePatchSourceId == id)
                    DEFAULT_PATCH_SOURCE.id else config.activePatchSourceId,
            )
        }
    }

    private fun config(active: PatchSource, vararg others: PatchSource) =
        AppConfig(
            patchSource = listOf(DEFAULT_PATCH_SOURCE, active, *others),
            activePatchSourceId = active.id,
            sourceChannelFlagsSeeded = true,
        )

    @Test
    fun `persisted colliding GitHub sources fail closed at manager initialization`() = runBlocking {
        val first = source("first", "owner-a/repo")
        val second = source("second", "owner/a-repo")
        val store = InMemoryConfig(config(first, second))
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, store)
            manager.initialize()
            assertNull(manager.getRepositoryForSource(first))
            assertNull(manager.getRepositoryForSource(second))
            assertFailsWith<IllegalStateException> {
                manager.getActiveRepositorySync()
            }
            assertEquals(2, manager.allSources.value.count { it.id == "first" || it.id == "second" })
        } finally {
            client.close()
        }
    }

    @Test
    fun `noncolliding source remains available despite unrelated configured GitHub source`() = runBlocking {
        val first = source("first", "owner-a/repo")
        val distinct = source("distinct", "owner/b-repo")
        val store = InMemoryConfig(config(first, distinct))
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, store)
            manager.initialize()
            assertEquals("owner-a/repo", manager.getActiveRepositorySync().repoPath)
            assertEquals("owner/b-repo", manager.getRepositoryForSource(distinct)?.repoPath)
        } finally {
            client.close()
        }
    }

    @Test
    fun `remove selected source switches actual manager repository to persisted default`() = runBlocking {
        val active = source("selected", "owner/selected")
        val store = InMemoryConfig(config(active))
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, store)
            manager.initialize()
            assertEquals("owner/selected", manager.getActiveRepositorySync().repoPath)
            manager.removeSource(active.id)
            assertEquals(DEFAULT_PATCH_SOURCE.name, manager.getActiveSourceName())
            assertEquals(RemotePatchSourceFactory.DEFAULT_REPO_PATH,
                manager.getActiveRepositorySync().repoPath)
            assertFalse(manager.allSources.value.any { it.id == active.id })
        } finally {
            client.close()
        }
    }

    @Test
    fun `removed inactive source preserves active repository and its release cache identity`() = runBlocking {
        val selected = source("selected", "owner/selected")
        val inactive = source("inactive", "owner/inactive")
        val store = InMemoryConfig(config(selected, inactive))
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, store)
            manager.initialize()
            val original = manager.getActiveRepositorySync()
            manager.removeSource(inactive.id)
            assertSame(original, manager.getActiveRepositorySync())
            assertFalse(manager.allSources.value.any { it.id == inactive.id })
        } finally {
            client.close()
        }
    }

    @Test
    fun `protected built-in source update uses persisted identity rather than forged edit`() = runBlocking {
        val store = InMemoryConfig(AppConfig(sourceChannelFlagsSeeded = true))
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, store)
            manager.initialize()
            val original = manager.getActiveRepositorySync()
            manager.updateSource(DEFAULT_PATCH_SOURCE.copy(
                url = "https://github.com/attacker/other", name = "Fake built-in",
                usePreRelease = true,
            ))
            assertEquals(DEFAULT_PATCH_SOURCE.name, manager.getActiveSourceName())
            assertEquals(DEFAULT_PATCH_SOURCE.url, store.config.patchSource.first().url)
            assertSame(original, manager.getActiveRepositorySync())
            assertEquals(true, store.config.patchSource.first().usePreRelease)
        } finally {
            client.close()
        }
    }

    @Test
    fun `unchanged or failed update keeps cache but persisted endpoint change rebuilds it`() = runBlocking {
        val active = source("selected", "owner/old")
        val store = InMemoryConfig(config(active))
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, store)
            manager.initialize()
            val original = manager.getActiveRepositorySync()
            manager.updateSource(active.copy(name = "Renamed"))
            assertSame(original, manager.getActiveRepositorySync())
            store.suppressUpdates = true
            manager.updateSource(active.copy(name = "Unpersisted",
                url = "https://github.com/owner/forged"))
            assertSame(original, manager.getActiveRepositorySync())
            assertEquals("Renamed", manager.getActiveSourceName())
            store.suppressUpdates = false
            manager.updateSource(active.copy(name = "Moved",
                url = "https://github.com/owner/new"))
            assertNotSame(original, manager.getActiveRepositorySync())
            assertEquals("owner/new", manager.getActiveRepositorySync().repoPath)
        } finally {
            client.close()
        }
    }
}
