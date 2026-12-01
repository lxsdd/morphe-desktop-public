/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine.model

import app.morphe.patcher.patch.FormFactor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class AppBuildNarrowingTest {
    private val packageName = "com.example.samepackage"

    private fun patch(name: String, vararg entries: CompatiblePackage) =
        PatchMetadata(name = name, compatiblePackages = entries.toList())

    private fun entry(factor: FormFactor?, pkg: String = packageName) =
        CompatiblePackage(name = pkg, formFactor = factor)

    @Test
    fun `TV and phone builds never show each others exclusive patches`() {
        val phone = patch("Phone", entry(FormFactor.MOBILE))
        val tv = patch("TV", entry(FormFactor.TV))
        val common = patch("Common", entry(null))
        val universal = patch("Universal")
        assertNull(phone.forBuild(packageName, FormFactor.TV))
        assertNull(tv.forBuild(packageName, FormFactor.MOBILE))
        assertSame(common, common.forBuild(packageName, FormFactor.TV))
        assertSame(universal, universal.forBuild(packageName, FormFactor.TV))
        assertEquals(setOf("TV", "Common", "Universal"),
            listOf(phone, tv, common, universal).mapNotNull { it.forBuild(packageName, FormFactor.TV) }
                .map { it.name }.toSet())
    }

    @Test
    fun `mixed patch keeps only supported current package entries and other app entries`() {
        val mixed = patch("Mixed", entry(FormFactor.MOBILE), entry(FormFactor.TV),
            entry(FormFactor.WEARABLE, "com.example.other"))
        val narrowed = mixed.forBuild(packageName, FormFactor.TV)!!
        assertEquals(listOf(FormFactor.TV, FormFactor.WEARABLE),
            narrowed.compatiblePackages.map { it.formFactor })
        assertEquals(2, narrowed.compatiblePackages.size)
        assertNull(mixed.forBuild(packageName, FormFactor.AUTOMOTIVE))
    }

    @Test
    fun `form factor decision uses declarations across all sources`() {
        val phone = patch("Phone", entry(FormFactor.MOBILE))
        val tv = patch("TV", entry(FormFactor.TV))
        assertEquals(setOf(FormFactor.MOBILE, FormFactor.TV),
            listOf(phone, tv).formFactorsOf(packageName))
        assertEquals(emptySet(), listOf(phone, tv).formFactorsOf("com.example.unknown"))
    }
}
