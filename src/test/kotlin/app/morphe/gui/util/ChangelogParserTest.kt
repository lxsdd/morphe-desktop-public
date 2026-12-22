/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.util

import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.data.repository.patchSourceChangelogUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChangelogParserTest {

    @Test
    fun `Codeberg changelog stays on configured provider and selected channel`() {
        val source = PatchSource(id = "cb", name = "Example", type = PatchSourceType.CODEBERG,
            url = "https://codeberg.org/example/patches")
        assertEquals("https://codeberg.org/example/patches/raw/branch/main/CHANGELOG.md",
            patchSourceChangelogUrl(source, false))
        assertEquals("https://codeberg.org/example/patches/raw/branch/dev/CHANGELOG.md",
            patchSourceChangelogUrl(source, true))
        assertEquals(null, patchSourceChangelogUrl(source.copy(type = PatchSourceType.GITHUB), false))
        assertEquals(null, patchSourceChangelogUrl(source.copy(url = "https://github.com/example/patches"), false))
        assertEquals(null, patchSourceChangelogUrl(source.copy(type = PatchSourceType.LOCAL), false))
        assertEquals("https://raw.githubusercontent.com/example/patches/main/CHANGELOG.md",
            patchSourceChangelogUrl(source.copy(type = PatchSourceType.GITHUB,
                url = "https://github.com/example/patches"), false))
    }

    private val sample = """
        ## [1.39.0](https://github.com/MorpheApp/morphe-patches/compare/v1.38.0...v1.39.0) (2026-08-05)

        ### 🐛 Bug Fixes

        * **YouTube - Hide ads:** Hide the new fullscreen promo ([abc1234](https://github.com/x/y/commit/abc1234))
        * **Reddit:** Fix crash on profile open

        ## [1.38.0](https://github.com/MorpheApp/morphe-patches/compare/v1.37.0...v1.38.0) (2026-08-01)

        ### ✨ Features

        * **YouTube Music:** Add track crossfade
        * Bump some dependency

        ## 1.37.0 (2026-07-20)

        ### 🐛 Bug Fixes

        * **YouTube:** Add experimental support for `21.25.523`
    """.trimIndent()

    private val entries = ChangelogParser.parse(sample)

    @Test
    fun `parses every heading style newest first`() {
        assertEquals(listOf("1.39.0", "1.38.0", "1.37.0"), entries.map { it.version })
        assertEquals("2026-08-05", entries.first().date)
        assertEquals("2026-07-20", entries.last().date)
    }

    @Test
    fun `scoped bullets are grouped by scope`() {
        val newest = entries.first().scopedBullets
        assertEquals(setOf("YouTube - Hide ads", "Reddit"), newest.keys)
        assertFalse(entries.first().content.contains("commit/abc1234"))
    }

    @Test
    fun `unscoped bullets are ignored`() {
        assertEquals(setOf("YouTube Music"), entries[1].scopedBullets.keys)
    }

    @Test
    fun `sub-scope matches its parent app`() {
        assertTrue(ChangelogParser.hasChangesFor(entries, "1.38.0", listOf("YouTube")))
    }

    @Test
    fun `only newer entries count`() {
        assertTrue(ChangelogParser.hasChangesFor(entries, "1.38.0", listOf("Reddit")))
        assertFalse(ChangelogParser.hasChangesFor(entries, "1.39.0", listOf("Reddit")))
    }

    @Test
    fun `an app untouched by newer entries gets no badge`() {
        assertFalse(ChangelogParser.hasChangesFor(entries, "1.38.0", listOf("YouTube Music")))
        assertTrue(ChangelogParser.hasChangesFor(entries, "1.37.0", listOf("YouTube Music")))
    }

    @Test
    fun `experimental support additions alone do not count`() {
        val onlyExperimental = entries.filter { it.version == "1.37.0" }
        assertFalse(ChangelogParser.hasChangesFor(onlyExperimental, "1.36.0", listOf("YouTube")))
    }

    @Test
    fun `a real bullet alongside an experimental addition still counts`() {
        val mixed = ChangelogParser.parse(
            """
            ## [2.0.0](https://x/compare/v1.0.0...v2.0.0) (2026-08-05)

            * **YouTube:** Add experimental support for `21.25.523`
            * **YouTube:** Fix seekbar rendering
            """.trimIndent()
        )
        assertTrue(ChangelogParser.hasChangesFor(mixed, "1.0.0", listOf("YouTube")))
    }

    @Test
    fun `empty name list never matches`() {
        assertFalse(ChangelogParser.hasChangesFor(entries, "1.36.0", emptyList()))
    }

    @Test
    fun `scope matching is case insensitive`() {
        assertTrue(ChangelogParser.hasChangesFor(entries, "1.38.0", listOf("reddit")))
    }

    @Test
    fun `unknown heading formats yield no entries`() {
        val foreign = ChangelogParser.parse("# Changelog\n\n- did some stuff\n- did more stuff")
        assertTrue(foreign.isEmpty())
    }

    @Test
    fun `sections parses features and fixes with proper kinds`() {
        val markdown = """
            ### ✨ Features
            * **Core:** Add new theme option
            * General performance tune

            ### 🐛 Bug Fixes
            * **UI:** Fix dialog alignment
        """.trimIndent()

        val sections = ChangelogParser.sections(markdown)
        assertEquals(2, sections.size)
        assertEquals(ChangelogSection.Kind.FEATURES, sections[0].kind)
        assertEquals(2, sections[0].changeCount)
        assertEquals("Core", sections[0].items[0].scope)
        assertEquals("Add new theme option", sections[0].items[0].text)
        assertEquals(null, sections[0].items[1].scope)

        assertEquals(ChangelogSection.Kind.FIXES, sections[1].kind)
        assertEquals(1, sections[1].changeCount)
        assertEquals("UI", sections[1].items[0].scope)
        assertEquals("Fix dialog alignment", sections[1].items[0].text)

        assertEquals(2, sections.countOf(ChangelogSection.Kind.FEATURES))
        assertEquals(1, sections.countOf(ChangelogSection.Kind.FIXES))
        assertEquals(0, sections.countOf(ChangelogSection.Kind.PERFORMANCE))
    }

    @Test
    fun `isPrerelease correctly identifies dev and stable versions`() {
        val devEntry = ChangelogEntry("1.20.0-dev.3", "2026-10-27", "")
        val stableEntry = ChangelogEntry("1.20.0", "2026-10-27", "")
        assertTrue(devEntry.isPrerelease)
        assertFalse(stableEntry.isPrerelease)
    }
    @Test fun `selected stable release never includes later dev-only fixes`() {
        val changes = ChangelogParser.parse("""
            ## [2.3.0-dev.5](https://x/compare) (2026-11-14)
            * **YouTube:** New dev-only feature
            ## [2.2.0](https://x/compare) (2026-11-10)
            * **Reddit:** Stable bug fix
        """.trimIndent())
        assertFalse(ChangelogParser.hasChangesFor(
            changes, "2.1.0", listOf("YouTube"), latestSelectedVersion = "2.2.0"))
        assertTrue(ChangelogParser.hasChangesFor(
            changes, "2.1.0", listOf("Reddit"), latestSelectedVersion = "2.2.0"))
        assertTrue(ChangelogParser.hasChangesFor(
            changes, "2.2.0", listOf("YouTube"), latestSelectedVersion = "2.3.0-dev.5"))
    }
    @Test
    fun `grouped official audio change belongs to YouTube and YouTube Music`() {
        val grouped = ChangelogParser.parse("""
            ## [2.4.0](https://x/compare/v2.3.0...v2.4.0) (2026-11-26)
            * **YouTube / YouTube Music - Force original audio:** Fix returning from background
        """.trimIndent())
        for (app in listOf("YouTube", "YouTube Music")) {
            assertTrue(ChangelogParser.hasChangesFor(grouped, "2.3.0", listOf(app), "2.4.0"))
            assertFalse(ChangelogParser.hasChangesFor(grouped, "2.4.0", listOf(app), "2.4.0"))
        }
        for (other in listOf("Reddit", "YouTube Kids", "Music", "SoundCloud")) {
            assertFalse(ChangelogParser.hasChangesFor(grouped, "2.3.0", listOf(other), "2.4.0"))
        }
    }

    @Test
    fun `group member matching cannot borrow similarly named app updates`() {
        val grouped = ChangelogParser.parse("""
            ## [2.5.0](https://x/compare) (2026-11-30)
            * **YouTube Music / Reddit:** Fix both applications
            * **YouTube Kids:** Fix kids-only crash
        """.trimIndent())
        assertFalse(ChangelogParser.hasChangesFor(grouped, "2.4.0", listOf("YouTube")))
        assertTrue(ChangelogParser.hasChangesFor(grouped, "2.4.0", listOf("YouTube Music")))
        assertTrue(ChangelogParser.hasChangesFor(grouped, "2.4.0", listOf("Reddit")))
    }

    @Test
    fun `grouped experimental additions cannot become stable patch updates`() {
        val grouped = ChangelogParser.parse("""
            ## [2.5.0-dev.7](https://x/compare) (2026-11-30)
            * **YouTube & YouTube Music - Player:** Fix glass controls
            ## [2.4.0](https://x/compare) (2026-11-26)
            * **YouTube / YouTube Music:** Add experimental support for 21.50.101
        """.trimIndent())
        assertFalse(ChangelogParser.hasChangesFor(grouped, "2.3.0", listOf("YouTube"), "2.4.0"))
        assertFalse(ChangelogParser.hasChangesFor(grouped, "2.3.0", listOf("YouTube Music"), "2.4.0"))
        assertTrue(ChangelogParser.hasChangesFor(grouped, "2.4.0", listOf("YouTube"), "2.5.0-dev.7"))
        assertTrue(ChangelogParser.hasChangesFor(grouped, "2.4.0", listOf("YouTube Music"), "2.5.0-dev.7"))
    }
}
