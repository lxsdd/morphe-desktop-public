/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine.options

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive

class PatchPreferencesBuildIsolationTest {
    private fun check(block: suspend (PatchPreferencesRepository) -> Unit) {
        val dir = Files.createTempDirectory("morphe-build-prefs").toFile()
        try {
            runBlocking { block(PatchPreferencesRepository(dir.resolve("preferences.json"))) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `saving phone build retains TV option values exactly`() = check { prefs ->
        prefs.save("source", "com.example", enabledPatchNames = setOf("TV"),
            disabledPatchNames = setOf("Phone"),
            options = mapOf("TV" to mapOf("subtitle" to JsonPrimitive("keep this"))))
        prefs.save("source", "com.example", enabledPatchNames = setOf("Phone"),
            disabledPatchNames = setOf("Other"), keeping = setOf("TV"))
        val saved = prefs.get("source", "com.example")!!.patches
        assertTrue(saved["TV"]!!.enabled)
        assertEquals(JsonPrimitive("keep this"), saved["TV"]!!.options["subtitle"])
        assertTrue(saved["Phone"]!!.enabled)
        assertFalse(saved["Other"]!!.enabled)
        assertEquals(3, saved.size)
    }

    @Test
    fun `default save still replaces previous entries for same build`() = check { prefs ->
        prefs.save("source", "com.example", enabledPatchNames = setOf("Legacy"),
            disabledPatchNames = emptySet())
        prefs.save("source", "com.example", enabledPatchNames = setOf("Current"),
            disabledPatchNames = emptySet())
        val saved = prefs.get("source", "com.example")!!.patches
        assertEquals(setOf("Current"), saved.keys)
    }

    @Test
    fun `different packages and sources stay isolated`() = check { prefs ->
        prefs.save("one", "com.example", enabledPatchNames = setOf("TV"),
            disabledPatchNames = emptySet())
        prefs.save("two", "com.example", enabledPatchNames = setOf("TV"),
            disabledPatchNames = emptySet())
        prefs.save("one", "com.other", enabledPatchNames = setOf("Car"),
            disabledPatchNames = emptySet())
        prefs.save("one", "com.example", enabledPatchNames = emptySet(),
            disabledPatchNames = setOf("Phone"), keeping = setOf("TV"))
        assertTrue(prefs.get("two", "com.example")!!.patches["TV"]!!.enabled)
        assertTrue(prefs.get("one", "com.other")!!.patches["Car"]!!.enabled)
        assertFalse(prefs.get("one", "com.example")!!.patches["Phone"]!!.enabled)
    }
}
