package app.morphe.engine.patches

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/** Pure identity tests; no owner's cache, signer keys, config or APKs are touched. */
class PatchCacheSourceIdentityTest {
    @Test
    fun `canonical github cache stays backward compatible while providers stay isolated`() {
        val path = RemotePatchSourceFactory.DEFAULT_REPO_PATH
        assertEquals(path, PatchCache.cacheKey(PatchProvider.GITHUB, path))
        val gitlab = PatchCache.cacheKey(PatchProvider.GITLAB, path)
        assertNotEquals(path, gitlab)
        assertNotEquals(PatchCache.cacheKey(PatchProvider.GITHUB, "gitlab/$path"), gitlab)
        val codeberg = PatchCache.cacheKey(PatchProvider.CODEBERG, path)
        assertNotEquals(path, codeberg)
        assertNotEquals(gitlab, codeberg)
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITHUB_PR, path, "7"))
        assertTrue(codeberg.startsWith("@codeberg@"))
        assertNotEquals(
            PatchCache.cacheKey(PatchProvider.CODEBERG, "owner-a/repo"),
            PatchCache.cacheKey(PatchProvider.CODEBERG, "owner/a-repo"),
        )
    }

    @Test
    fun `two pull requests never share repo cache or each others signer pins`() {
        val path = "owner/patches"
        val main = PatchCache.cacheKey(PatchProvider.GITHUB, path)
        val pr17 = PatchCache.cacheKey(PatchProvider.GITHUB_PR, path, "17")
        val pr18 = PatchCache.cacheKey(PatchProvider.GITHUB_PR, path, "18")
        assertNotEquals(main, pr17)
        assertNotEquals(main, pr18)
        assertNotEquals(pr17, pr18)
        assertNotEquals(pr17, PatchCache.cacheKey(PatchProvider.GITLAB, path))
        // Legacy separator flattening previously collided for these two slugs.
        val firstSlug = "owner-a/repo"
        val secondSlug = "owner/a-repo"
        assertNotEquals(
            PatchCache.cacheKey(PatchProvider.GITLAB, firstSlug),
            PatchCache.cacheKey(PatchProvider.GITLAB, secondSlug),
        )
        assertNotEquals(
            PatchCache.cacheKey(PatchProvider.GITHUB_PR, firstSlug, "17"),
            PatchCache.cacheKey(PatchProvider.GITHUB_PR, secondSlug, "17"),
        )
    }

    @Test
    fun `legacy signer and refusal state block scoped source until separately trusted`() {
        val root = java.nio.file.Files.createTempDirectory("morphe-origin-guard-").toFile()
        val path = "owner/patches"
        val scoped = PatchCache.cacheKey(PatchProvider.GITLAB, path)
        try {
            val old = java.io.File(root, "owner-patches").apply { mkdirs() }
            val key = java.io.File(old, "signing.key").apply { writeText("pinned-elsewhere") }
            assertTrue(PatchCache.unresolvedLegacyTrustAt(root, path, scoped))
            val newDir = java.io.File(root, scoped.replace("/", "-")).apply { mkdirs() }
            java.io.File(newDir, "signing.key").apply { writeText("explicitly-reviewed") }
            assertFalse(PatchCache.unresolvedLegacyTrustAt(root, path, scoped))
            java.io.File(newDir, "signing.key").delete()
            key.delete()
            java.io.File(old, "refused-release").apply { writeText("refused") }
            assertTrue(PatchCache.unresolvedLegacyTrustAt(root, path, scoped))
            assertFalse(PatchCache.unresolvedLegacyTrustAt(root, path, path))
        } finally {
            root.deleteRecursively()
        }
    }


    @Test
    fun `remote release tags and asset names are portable single components`() {
        val asset = app.morphe.engine.model.ReleaseAsset(
            name = "patches-2.8.2.mpp", downloadUrl = "https://example.com/bundle"
        )
        val release = app.morphe.engine.model.Release(tagName = "v2.8.2", assets = listOf(asset))
        assertEquals("v2.8.2__patches-2.8.2.mpp", PatchCache.cachedFileName(release, asset))
        for (bad in listOf("../escape.mpp", "..\\escape.mpp", "C:\\victim.mpp",
            "/tmp/escape.mpp", "a/b.mpp", "a\\b.mpp", "CON.mpp", "aux.mpp",
            "bad?.mpp", "trailing.mpp.", "name.mpp ", "line\nbreak.mpp")) {
            assertFailsWith<IllegalArgumentException>(bad) {
                PatchCache.cachedFileName(release, asset.copy(name = bad))
            }
        }
        for (bad in listOf(".", "..", "../escape", "v2\\escape", "C:temp",
            "AUX", "v2/evil", "v2 ")) {
            assertFailsWith<IllegalArgumentException>(bad) {
                PatchCache.cachedFileName(release.copy(tagName = bad), asset)
            }
        }
        assertFailsWith<IllegalArgumentException> {
            PatchCache.cachedFileName(release.copy(tagName = "v" + "a".repeat(180)),
                asset.copy(name = "p".repeat(177) + ".mpp"))
        }
    }

    @Test
    fun `pull request without a numeric identity is rejected instead of merging trust`() {
        assertFailsWith<IllegalArgumentException> {
            PatchCache.cacheKey(PatchProvider.GITHUB_PR, "owner/repo")
        }
        assertFailsWith<IllegalArgumentException> {
            PatchCache.cacheKey(PatchProvider.GITHUB_PR, "owner/repo", "not-a-number")
        }
    }
}
