package app.morphe.gui.data.repository

import app.morphe.engine.patches.PatchProvider
import app.morphe.engine.patches.RemotePatchSourceFactory
import app.morphe.gui.data.model.DEFAULT_PATCH_SOURCE
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Original provider/manager path: no network request, private user config or APK writes. */
class PatchSourceEndpointIdentityTest {
    private fun source(id: String, kind: PatchSourceType, url: String?) =
        PatchSource(id = id, name = "Configured $id", type = kind, url = url)

    @Test
    fun `only real repository domains and HTTPS can define a remote source`() {
        val factory = RemotePatchSourceFactory
        assertNull(factory.parse("https://evil.invalid/github.com/owner/repo"))
        assertNull(factory.parse("https://github.com.evil.invalid/owner/repo"))
        assertNull(factory.parse("https://evil.invalid/morphe.software/add-source?github=owner/repo"))
        assertNull(factory.parse("http://github.com/owner/repo"))
        assertNull(factory.parse("https://user@github.com/owner/repo"))
        assertNull(factory.parse("https://github.com/owner/%2e%2e"))
        assertNull(factory.parse("https://github.com:443/owner/repo"))
        assertNull(factory.parse("https://codeberg.org.evil.invalid/owner/repo"))
        assertNull(factory.parse("https://evil.invalid/codeberg.org/owner/repo"))
        assertNull(factory.parse("http://codeberg.org/owner/repo"))
        assertNull(factory.parse("https://user@codeberg.org/owner/repo"))
        assertNull(factory.parse("https://codeberg.org:443/owner/repo"))
        assertNull(factory.parse("https://codeberg.org/owner/%2e%2e"))
        assertNull(factory.parse("https://codeberg.org/owner/repo/src/branch/main"))
    }

    @Test
    fun `canonical github gitlab pull and official deep link remain supported`() {
        val gh = assertNotNull(RemotePatchSourceFactory.parse("https://github.com/owner/repo"))
        assertEquals(PatchProvider.GITHUB, gh.provider)
        assertEquals("owner/repo", gh.repoPath)
        assertEquals("owner/repo", RemotePatchSourceFactory.parse("owner/repo")?.repoPath)
        assertEquals("owner/repo", RemotePatchSourceFactory.parse("github.com/owner/repo")?.repoPath)
        val pr = assertNotNull(RemotePatchSourceFactory.parse("https://github.com/owner/repo/pull/42"))
        assertEquals(PatchProvider.GITHUB_PR, pr.provider)
        assertEquals("42", pr.prNumber)
        assertEquals(PatchProvider.GITLAB, RemotePatchSourceFactory.parse(
            "https://gitlab.com/owner/repo"
        )?.provider)
        assertEquals("owner/repo", RemotePatchSourceFactory.parse(
            "https://morphe.software/add-source?github=owner/repo"
        )?.repoPath)
        assertEquals("v1.2.3", RemotePatchSourceFactory.parse(
            "https://github.com/owner/repo/releases/tag/v1.2.3"
        )?.pinnedTag)
        assertEquals("v1.2.4", RemotePatchSourceFactory.parse(
            "https://gitlab.com/owner/repo/releases/v1.2.4"
        )?.pinnedTag)
        assertEquals("v1.2.5", RemotePatchSourceFactory.parse(
            "https://gitlab.com/owner/repo/-/releases/v1.2.5"
        )?.pinnedTag)
        val codeberg = assertNotNull(RemotePatchSourceFactory.parse("https://codeberg.org/owner/repo"))
        assertEquals(PatchProvider.CODEBERG, codeberg.provider)
        assertEquals("owner/repo", codeberg.repoPath)
        assertEquals("https://codeberg.org/owner/repo", codeberg.canonicalUrl)
        assertEquals(PatchProvider.CODEBERG, RemotePatchSourceFactory.parse("codeberg.org/owner/repo")?.provider)
        assertEquals("v1.2.6", RemotePatchSourceFactory.parse(
            "https://codeberg.org/owner/repo/releases/tag/v1.2.6"
        )?.pinnedTag)
    }

    @Test
    fun `invalid mismatched and spoofed custom endpoints never resolve to official patches`() {
        val client = HttpClient(OkHttp)
        try {
            val manager = PatchSourceManager(client, ConfigRepository())
            assertNull(manager.getRepositoryForSource(source("broken", PatchSourceType.GITHUB, "wrong origin")))
            assertNull(manager.getRepositoryForSource(source("missing", PatchSourceType.GITHUB, null)))
            assertNull(manager.getRepositoryForSource(source("spoofed", PatchSourceType.GITHUB,
                "https://evil.invalid/github.com/MorpheApp/morphe-patches")))
            assertNull(manager.getRepositoryForSource(source("provider", PatchSourceType.GITLAB,
                "https://github.com/owner/repo")))
            assertNull(manager.getRepositoryForSource(source("codeberg-provider-mismatch", PatchSourceType.CODEBERG,
                "https://github.com/owner/repo")))
            assertNull(manager.getRepositoryForSource(source("github-provider-mismatch", PatchSourceType.GITHUB,
                "https://codeberg.org/owner/repo")))
            assertNull(manager.getRepositoryForSource(DEFAULT_PATCH_SOURCE.copy(
                url = "https://github.com/owner/other"
            )))
            assertNull(manager.getRepositoryForSource(source("local", PatchSourceType.LOCAL, null)))
            assertEquals(RemotePatchSourceFactory.DEFAULT_REPO_PATH,
                manager.getRepositoryForSource(DEFAULT_PATCH_SOURCE)?.repoPath)
            assertEquals("owner/repo",
                manager.getRepositoryForSource(source("valid", PatchSourceType.GITHUB,
                    "https://github.com/owner/repo"))?.repoPath)
            assertEquals("owner/repo",
                manager.getRepositoryForSource(source("gitlab", PatchSourceType.GITLAB,
                    "https://gitlab.com/owner/repo"))?.repoPath)
            val codebergRepo = assertNotNull(manager.getRepositoryForSource(
                source("codeberg", PatchSourceType.CODEBERG, "https://codeberg.org/owner/repo")))
            assertEquals("owner/repo", codebergRepo.repoPath)
            assertEquals(PatchProvider.CODEBERG, codebergRepo.remoteSource.provider)
            assertEquals("owner/repo",
                manager.getRepositoryForSource(source("pr", PatchSourceType.GITHUB,
                    "https://github.com/owner/repo/pull/42"))?.repoPath)
        } finally {
            client.close()
        }
    }
}
