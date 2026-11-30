/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PatchBuildCodeCompatibilityTest {
    @Test fun `allowlisted APK build codes and ABI union`() {
        assertTrue(matchesDeclaredBuildCodes(listOf(setOf(111), setOf(222)), 222L))
        assertTrue(matchesDeclaredBuildCodes(listOf(setOf(111, 222)), 111L))
        assertFalse(matchesDeclaredBuildCodes(listOf(setOf(111, 222)), 333L))
        assertFalse(matchesDeclaredBuildCodes(listOf(setOf(111)), null))
    }

    @Test fun `unrestricted and universal remain usable`() {
        assertTrue(matchesDeclaredBuildCodes(emptyList(), null))
        assertTrue(matchesDeclaredBuildCodes(listOf(emptySet()), null))
        assertTrue(matchesDeclaredBuildCodes(listOf(null, setOf(111)), 777L))
    }

    @Test fun `avoid narrowing actual APK version code to signed int`() {
        assertTrue(matchesDeclaredBuildCodes(listOf(setOf(Int.MAX_VALUE)), Int.MAX_VALUE.toLong()))
        assertFalse(matchesDeclaredBuildCodes(listOf(setOf(Int.MAX_VALUE)), Int.MAX_VALUE.toLong() + 1))
    }
}
