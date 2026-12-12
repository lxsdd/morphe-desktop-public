/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.data.repository

import app.morphe.engine.patches.RemotePatchSourceFactory
import app.morphe.engine.util.PortablePaths
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType

object PatchSourceDuplicateGuard {
    data class AddResult(val sources: List<PatchSource>, val added: Boolean)

    fun addIfUnique(existing: List<PatchSource>, candidate: PatchSource): AddResult =
        if (existing.any { sameSource(it, candidate) || sharesAmbiguousLegacyGitHubCache(it, candidate) })
            AddResult(existing, false)
        else AddResult(existing + candidate, true)

    /**
     * Historical GitHub cache directories flatten owner/repo to owner-repo.
     * Different repositories may therefore share both downloaded bundles
     * and signer pins (e.g. owner-a/repo vs owner/a-repo). We cannot migrate
     * unknown legacy trust without owner review. Refuse *new* collisions,
     * and let the manager block older already-persisted conflicts.
     *
     * Pull requests and GitLab now have distinct provider-scoped cache keys.
     */
    fun sharesAmbiguousLegacyGitHubCache(first: PatchSource, second: PatchSource): Boolean {
        val a = legacyGitHubCacheIdentity(first) ?: return false
        val b = legacyGitHubCacheIdentity(second) ?: return false
        return a.first != b.first && a.second == b.second
    }

    /** (canonical repository origin, case-folded historic filesystem slot). */
    private fun legacyGitHubCacheIdentity(source: PatchSource): Pair<String, String>? {
        val path = when (source.type) {
            PatchSourceType.DEFAULT -> {
                if (source.url.isNullOrBlank()) {
                    RemotePatchSourceFactory.DEFAULT_REPO_PATH
                } else {
                    val parsed = RemotePatchSourceFactory.parse(source.url) ?: return null
                    if (parsed.provider != app.morphe.engine.patches.PatchProvider.GITHUB ||
                        !parsed.repoPath.equals(RemotePatchSourceFactory.DEFAULT_REPO_PATH, ignoreCase = true)
                    ) return null
                    parsed.repoPath
                }
            }
            PatchSourceType.GITHUB -> {
                val parsed = source.url?.let(RemotePatchSourceFactory::parse) ?: return null
                if (parsed.provider != app.morphe.engine.patches.PatchProvider.GITHUB) return null
                parsed.repoPath
            }
            else -> return null
        }
        val canonical = path.lowercase()
        return canonical to canonical.replace("/", "-")
    }

    fun sameSource(first: PatchSource, second: PatchSource): Boolean =
        identity(first) == identity(second)

    private fun identity(source: PatchSource): String {
        if (source.type == PatchSourceType.LOCAL) {
            val path = source.filePath?.trim().orEmpty()
            if (path.isNotEmpty()) {
                val canonical = runCatching { PortablePaths.resolve(path).canonicalPath }
                    .getOrElse { PortablePaths.resolve(path).absoluteFile.normalize().path }
                val normalized = if (System.getProperty("os.name").contains("windows", ignoreCase = true)) {
                    canonical.lowercase()
                } else canonical
                return "local:$normalized"
            }
        }

        source.url?.let(RemotePatchSourceFactory::parse)?.let { parsed ->
            // Each GitHub PR is a distinct source and may publish a
            // different experimental MPP from the same parent repository.
            val pr = parsed.prNumber?.let { ":pr-$it" }.orEmpty()
            return "remote:${parsed.provider.name.lowercase()}:${parsed.repoPath.lowercase()}$pr"
        }
        return "id:${source.id}"
    }
}
