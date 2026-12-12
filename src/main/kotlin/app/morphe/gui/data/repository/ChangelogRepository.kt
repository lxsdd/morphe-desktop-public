/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.data.repository

import app.morphe.engine.network.HttpService
import app.morphe.engine.network.codebergHttpService
import app.morphe.engine.patches.PatchProvider
import app.morphe.engine.patches.RemotePatchSourceFactory
import app.morphe.engine.util.Logger
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.util.ChangelogEntry
import app.morphe.gui.util.ChangelogParser
import io.ktor.client.HttpClient
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ChangelogRepository(
    httpClient: HttpClient,
) {
    private val http = HttpService(httpClient)
    private val mutex = Mutex()
    private data class CachedEntries(val entries: List<ChangelogEntry>, val fetchedAt: Long)
    private val cache = mutableMapOf<String, CachedEntries>()
    private val cacheTtlMs = 5 * 60 * 1000L

    /** Explicit source refresh invalidates both source and desktop changelogs. */
    suspend fun invalidate() = mutex.withLock { cache.clear() }

    private fun fresh(url: String): List<ChangelogEntry>? =
        cache[url]?.takeIf { System.currentTimeMillis() - it.fetchedAt < cacheTtlMs }?.entries

    suspend fun entriesFor(source: PatchSource, prerelease: Boolean): List<ChangelogEntry>? =
        withContext(Dispatchers.IO) {
            val url = patchSourceChangelogUrl(source, prerelease) ?: return@withContext null
            mutex.withLock {
                fresh(url)?.let { return@withContext it }
                val entries = try {
                    val sourceHttp = if (source.type == PatchSourceType.CODEBERG) codebergHttpService else http
                    ChangelogParser.parse(sourceHttp.request<String>(url))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.debug("Changelog unavailable for '${source.name}' at $url: ${e.message}")
                    return@withContext null
                }
                if (entries.isEmpty()) {
                    Logger.debug("Changelog at $url parsed to zero entries, treating as unavailable")
                    return@withContext null
                }
                cache[url] = CachedEntries(entries, System.currentTimeMillis())
                entries
            }
        }

    suspend fun desktopEntries(prerelease: Boolean): List<ChangelogEntry>? =
        withContext(Dispatchers.IO) {
            val branch = if (prerelease) "dev" else "main"
            val url = "$GITHUB_RAW_BASE/MorpheApp/morphe-desktop/refs/heads/$branch/$CHANGELOG_FILE"
            mutex.withLock {
                fresh(url)?.let { return@withContext it }
                val rawMarkdown = try {
                    http.request<String>(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.debug("Remote desktop changelog unavailable at $url: ${e.message}, trying local fallback")
                    try {
                        File("CHANGELOG.md").takeIf { it.exists() }?.readText()
                            ?: javaClass.getResourceAsStream("/CHANGELOG.md")?.bufferedReader()?.use { it.readText() }
                    } catch (_: Exception) {
                        null
                    }
                } ?: return@withContext null

                val entries = ChangelogParser.parse(rawMarkdown)
                if (entries.isNotEmpty()) {
                    cache[url] = CachedEntries(entries, System.currentTimeMillis())
                }
                entries.ifEmpty { null }
            }
        }

}

/** Read-only changelog metadata; never changes signer or source state. */
internal fun patchSourceChangelogUrl(source: PatchSource, prerelease: Boolean): String? {
    if (source.type == PatchSourceType.LOCAL) return null
    val url = source.url?.takeIf { it.isNotBlank() } ?: return null
    val parsed = RemotePatchSourceFactory.parse(url) ?: return null
    if ((source.type == PatchSourceType.CODEBERG) != (parsed.provider == PatchProvider.CODEBERG)) return null
    val branch = if (prerelease) "dev" else "main"
    return when (parsed.provider) {
        PatchProvider.GITHUB -> "$GITHUB_RAW_BASE/${parsed.repoPath}/$branch/$CHANGELOG_FILE"
        PatchProvider.GITLAB -> "$GITLAB_BASE/${parsed.repoPath}/-/raw/$branch/$CHANGELOG_FILE"
        PatchProvider.CODEBERG -> "https://codeberg.org/${parsed.repoPath}/raw/branch/$branch/$CHANGELOG_FILE"
        PatchProvider.GITHUB_PR -> null
    }
}

private const val GITHUB_RAW_BASE = "https://raw.githubusercontent.com"
private const val GITLAB_BASE = "https://gitlab.com"
private const val CHANGELOG_FILE = "CHANGELOG.md"
