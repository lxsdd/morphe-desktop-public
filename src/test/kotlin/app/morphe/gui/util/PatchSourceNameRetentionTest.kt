package app.morphe.gui.util

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** No online source/actual config mutation; exact display-name policy. */
class PatchSourceNameRetentionTest {
    @Test
    fun `user assigned names survive a changing bundle manifest`() {
        assertTrue(PatchSourceNaming.keepConfiguredName(
            "Meine Instagram-Patches", "https://github.com/crimera/piko", null))
        assertTrue(PatchSourceNaming.keepConfiguredName(
            "Private local patches", null, "/tmp/current-source.mpp"))
        assertTrue(PatchSourceNaming.keepConfiguredName(
            "Morphe Patches", null, null))
    }

    @Test
    fun `automatically derived or corrupt names can be corrected from the manifest`() {
        assertFalse(PatchSourceNaming.keepConfiguredName(
            "crimera/piko", "https://github.com/crimera/piko", null))
        assertFalse(PatchSourceNaming.keepConfiguredName(
            "patches-2.5.0.mpp", "https://github.com/MorpheApp/morphe-patches", null))
        assertFalse(PatchSourceNaming.keepConfiguredName(
            "current-source", null, "/tmp/current-source.mpp"))
        assertFalse(PatchSourceNaming.keepConfiguredName("", null, null))
    }
}
