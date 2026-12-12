/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.patches

import app.morphe.engine.network.HttpService
import app.morphe.engine.network.codebergHttpService
import io.ktor.client.HttpClient

/** URL parsing and provider detection for remote patch sources (GitHub, GitLab, pull requests, deep links). */
object RemotePatchSourceFactory {

    const val DEFAULT_REPO_PATH = "MorpheApp/morphe-patches"

    /** Key the releases of [DEFAULT_REPO_PATH] are signed with, see [app.morphe.patcher.patch.PatchBundleSignature]. */
    const val OFFICIAL_PATCHES_SIGNING_KEY = "g8Ys9leTu2yeixojeR35HrNkK6eOSLpA6nNIizRutqI="

    private val githubTagRegex = Regex("""github\.com/[^/]+/[^/]+/releases?/tag/([^/?#]+)""")
    private val gitlabTagRegex = Regex("""gitlab\.com/[^/]+/[^/]+(?:/-)?/releases/([^/?#]+)""")

    /** Normalizes a raw path or URL, restoring double slashes if collapsed. */
    fun normalizeInput(input: String): String {
        val trimmed = input.trim()
        return when {
            trimmed.startsWith("https:/") && !trimmed.startsWith("https://") ->
                "https://" + trimmed.removePrefix("https:/")
            trimmed.startsWith("http:/") && !trimmed.startsWith("http://") ->
                "http://" + trimmed.removePrefix("http:/")
            else -> trimmed
        }
    }

    /** Resolves only actual trusted host origins; URL substrings are not origin evidence. */
    fun parse(input: String): Parsed? {
        val normalized = normalizeInput(input)
        if (normalized.isBlank()) return null

        // Bare owner/repo is a documented GitHub shortcut, not an arbitrary URL.
        if (normalized.matches(Regex("""[A-Za-z0-9][A-Za-z0-9_-]*/[A-Za-z0-9._-]+"""))) {
            return buildParsed(normalized, PatchProvider.GITHUB)
        }

        val uriInput = if (normalized.startsWith("github.com/") ||
            normalized.startsWith("gitlab.com/") ||
            normalized.startsWith("codeberg.org/")
        ) "https://$normalized" else normalized
        val uri = runCatching { java.net.URI(uriInput) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.userInfo != null || uri.port != -1 ||
            uri.rawPath?.contains('%') == true
        ) return null

        // Refuse lookalike domains and nested github.com / add-source strings.
        val isGithub = host == "github.com" || host == "www.github.com"
        val isGitlab = host == "gitlab.com" || host == "www.gitlab.com"
        val isCodeberg = host == "codeberg.org" || host == "www.codeberg.org"
        if (host == "morphe.software") {
            if (uri.path != "/add-source") return null
            val query = uri.rawQuery ?: return null
            Regex("(?:^|&)github=([^&]+)").find(query)?.let { match ->
                return buildParsed(match.groupValues[1], PatchProvider.GITHUB)
            }
            Regex("(?:^|&)gitlab=([^&]+)").find(query)?.let { match ->
                return buildParsed(match.groupValues[1], PatchProvider.GITLAB)
            }
            return null
        }
        if (!isGithub && !isGitlab && !isCodeberg) return null
        val parts = uri.rawPath?.trim('/')?.split('/') ?: return null
        if (parts.size < 2) return null
        val path = "${parts[0]}/${parts[1]}"

        if (isGithub && parts.size >= 4 &&
            parts[2] == "pull" && parts[3].matches(Regex("""[0-9]+"""))
        ) {
            return buildParsed(path, PatchProvider.GITHUB_PR)?.copy(prNumber = parts[3])
        }

        // New providers must not accept misleading arbitrary nested paths.
        // Codeberg repository URLs or explicit release-tag pages are supported.
        if (isCodeberg &&
            parts.size != 2 &&
            !(parts.size == 5 && parts[2] == "releases" && parts[3] == "tag")
        ) return null
        val provider = when {
            isGithub -> PatchProvider.GITHUB
            isCodeberg -> PatchProvider.CODEBERG
            else -> PatchProvider.GITLAB
        }
        val parsed = buildParsed(path, provider) ?: return null
        val releaseTag = if ((isGithub || isCodeberg) && parts.size >= 5 &&
            parts[2] in listOf("release", "releases") && parts[3] == "tag"
        ) parts[4] else if (isGitlab && parts.size >= 5 &&
            parts[2] == "-" && parts[3] == "releases"
        ) parts[4] else if (isGitlab && parts.size >= 4 &&
            parts[2] == "releases"
        ) parts[3] else null
        return parsed.copy(pinnedTag = releaseTag)
    }

    /** Parses and instantiates a [RemotePatchSource] from [input]. */
    fun from(input: String, httpClient: HttpClient): RemotePatchSource? =
        parse(input)?.instantiate(httpClient)

    /** Builds a [RemotePatchSource] for known provider and [repoPath] without URL parsing. */
    fun build(provider: PatchProvider, repoPath: String, httpClient: HttpClient): RemotePatchSource {
        if (provider == PatchProvider.GITHUB_PR) {
            val match = Regex("([^/]+)/([^/]+)/pull/(\\d+)").find(repoPath)
            if (match != null) {
                return Parsed(
                    PatchProvider.GITHUB_PR,
                    "${match.groupValues[1]}/${match.groupValues[2]}",
                    prNumber = match.groupValues[3],
                ).instantiate(httpClient)
            }
        }
        return Parsed(provider, repoPath).instantiate(httpClient)
    }

    private fun buildParsed(rawPath: String, provider: PatchProvider, pinnedTag: String? = null): Parsed? {
        val clean = rawPath.trimEnd('/').removeSuffix(".git")
        if (!clean.matches(Regex("""[A-Za-z0-9][A-Za-z0-9_-]*/[A-Za-z0-9._-]+"""))) return null
        return Parsed(provider, clean, pinnedTag = pinnedTag)
    }

    /** Parsed remote patch source descriptor. */
    data class Parsed(
        val provider: PatchProvider,
        val repoPath: String,
        val prNumber: String? = null,
        val pinnedTag: String? = null,
    ) {
        val canonicalUrl: String
            get() = when (provider) {
                PatchProvider.GITHUB -> "https://github.com/$repoPath"
                PatchProvider.GITLAB -> "https://gitlab.com/$repoPath"
                PatchProvider.CODEBERG -> "https://codeberg.org/$repoPath"
                PatchProvider.GITHUB_PR -> "https://github.com/$repoPath/pull/$prNumber"
            }

        fun instantiate(httpClient: HttpClient): RemotePatchSource {
            val service = HttpService(httpClient)
            return when (provider) {
                PatchProvider.GITHUB -> GitHubPatchSource(service, repoPath)
                PatchProvider.GITLAB -> GitLabPatchSource(service, repoPath)
                PatchProvider.CODEBERG -> CodebergPatchSource(codebergHttpService, repoPath)
                PatchProvider.GITHUB_PR -> {
                    val parts = repoPath.split('/')
                    val owner = parts.getOrNull(0) ?: ""
                    val repo = parts.getOrNull(1) ?: ""
                    PullRequestPatchSource(service, owner, repo, prNumber ?: "")
                }
            }
        }
    }
}
