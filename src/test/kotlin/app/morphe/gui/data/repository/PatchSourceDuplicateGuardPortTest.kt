package app.morphe.gui.data.repository

import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class PatchSourceDuplicateGuardPortTest {
    private fun github(id: String, url: String) = PatchSource(
        id = id, name = id, type = PatchSourceType.GITHUB, url = url
    )

    @Test
    fun `repository case and git suffix do not create duplicate sources`() {
        val original = github("first", "https://github.com/Example/Patches")
        val equivalent = github("second", "https://github.com/example/patches.git")
        val result = PatchSourceDuplicateGuard.addIfUnique(listOf(original), equivalent)
        assertFalse(result.added)
        assertEquals(listOf(original), result.sources)
    }

    @Test
    fun `distinct repositories and hosting providers remain separate`() {
        val original = github("one", "https://github.com/Example/Patches")
        val other = github("two", "https://github.com/Example/Different")
        val differentProvider = PatchSource(
            id = "three", name = "three", type = PatchSourceType.GITLAB,
            url = "https://gitlab.com/Example/Patches"
        )
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(original), other).added)
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(original), differentProvider).added)
    }

    @Test
    fun `separate GitHub PRs under one repository remain independently addable`() {
        val first = github("pr-42", "https://github.com/owner/repo/pull/42")
        val same = github("pr-42-again", "https://github.com/owner/repo/pull/42")
        val second = github("pr-43", "https://github.com/owner/repo/pull/43")
        val stable = github("stable", "https://github.com/owner/repo")
        assertFalse(PatchSourceDuplicateGuard.addIfUnique(listOf(first), same).added)
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(first), second).added)
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(first), stable).added)
    }

    @Test
    fun `different GitHub repository names cannot reuse one legacy signer cache directory`() {
        val first = github("first", "https://github.com/owner-a/repo")
        val colliding = github("second", "https://github.com/owner/a-repo")
        val safe = github("third", "https://github.com/owner/b-repo")
        assertFalse(PatchSourceDuplicateGuard.sameSource(first, colliding))
        assertTrue(PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(first, colliding))
        assertFalse(PatchSourceDuplicateGuard.addIfUnique(listOf(first), colliding).added)
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(first), safe).added)
        assertFalse(PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(first, safe))
    }

    @Test
    fun `PR and GitLab sources remain addable despite legacy GitHub slash alias`() {
        val first = github("first", "https://github.com/owner-a/repo")
        val pr = github("pr", "https://github.com/owner/a-repo/pull/42")
        val gitlab = PatchSource(
            id = "gitlab", name = "gitlab", type = PatchSourceType.GITLAB,
            url = "https://gitlab.com/owner/a-repo",
        )
        assertFalse(PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(first, pr))
        assertFalse(PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(first, gitlab))
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(first), pr).added)
        assertTrue(PatchSourceDuplicateGuard.addIfUnique(listOf(first), gitlab).added)
    }

    @Test
    fun `identical local path is not added twice`() {
        val original = PatchSource(
            id = "local-one", name = "local-one", type = PatchSourceType.LOCAL, filePath = "safe-fixture.mpp"
        )
        val same = original.copy(id = "local-two", name = "local-two")
        assertFalse(PatchSourceDuplicateGuard.addIfUnique(listOf(original), same).added)
    }
}
