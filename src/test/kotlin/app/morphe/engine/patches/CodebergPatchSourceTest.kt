package app.morphe.engine.patches

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** No online requests, local owner data, cache mutation or signer enrollment. */
class CodebergPatchSourceTest {
    @Test
    fun `only real Codeberg HTTPS release assets may be downloaded`() {
        assertTrue(isCodebergReleaseAssetUrl(
            "https://codeberg.org/owner/repo/releases/download/v1.0/patches.mpp"))
        assertTrue(isCodebergReleaseAssetUrl(
            "https://www.codeberg.org/owner/repo/releases/download/v1.0/patches.mpp"))
        for (invalid in listOf(
            "http://codeberg.org/owner/repo/releases/download/v1.0/patches.mpp",
            "https://codeberg.org.evil.invalid/owner/repo/patches.mpp",
            "https://evil.invalid/codeberg.org/owner/repo/patches.mpp",
            "https://evil.invalid@codeberg.org/owner/repo/patches.mpp",
            "https://codeberg.org:443/owner/repo/patches.mpp",
            "file:///tmp/patches.mpp",
            "https://github.com/owner/repo/releases/download/v1.0/patches.mpp",
            "https://codeberg.org",
            "not a url",
        )) assertFalse(isCodebergReleaseAssetUrl(invalid), invalid)
    }

    @Test
    fun `same repository slug never aliases Github Gitlab or pull request trust`() {
        val path = "owner/patches"
        val codeberg = PatchCache.cacheKey(PatchProvider.CODEBERG, path)
        assertTrue(codeberg.startsWith("@codeberg@"))
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITHUB, path))
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITLAB, path))
        assertNotEquals(codeberg, PatchCache.cacheKey(PatchProvider.GITHUB_PR, path, "7"))
    }
}
