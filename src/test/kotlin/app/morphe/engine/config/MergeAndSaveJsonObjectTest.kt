/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.config

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Disposable test files only: never touch the installed user's config.json. */
class MergeAndSaveJsonObjectTest {
    private val root = Files.createTempDirectory("morphe-config-concurrency-test").toFile()
    private val file = root.resolve("config.json")
    private val json = Json { prettyPrint = true }

    @AfterTest
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun concurrentGuiAndEngineStyleWritesPreserveAllUnrelatedKeys() {
        val writers = 6
        val rounds = 16
        val begin = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(writers)
        try {
            val tasks = (0 until writers).map { writer ->
                pool.submit {
                    begin.await()
                    repeat(rounds) { i ->
                        mergeAndSaveJsonObject(
                            file, json,
                            buildJsonObject { put("w$writer-key-$i", "value-$i") }
                        )
                    }
                }
            }
            begin.countDown()
            tasks.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }

        val result = json.parseToJsonElement(file.readText()).jsonObject
        val expectedKeys = (0 until writers).flatMap { writer ->
            (0 until rounds).map { i -> "w$writer-key-$i" }
        }.toSet()
        assertEquals(expectedKeys, result.keys)
        assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun changingGuiOptionsCannotEraseUnknownKeysOrSensitiveValues() {
        file.writeText("""{"keystorePassword":"secret","sourceOwner":"existing","gui":true}""")
        mergeAndSaveJsonObject(file, json, buildJsonObject { put("gui", false) })
        val saved = json.parseToJsonElement(file.readText()).jsonObject
        assertEquals("secret", saved["keystorePassword"]?.jsonPrimitive?.content)
        assertEquals("existing", saved["sourceOwner"]?.jsonPrimitive?.content)
        assertEquals("false", saved["gui"]?.jsonPrimitive?.content)
    }

    @Test
    fun malformedExistingConfigIsNotDiscardedOrOverwritten() {
        val corrupt = """{"keystorePassword":"secret","trustedSources":["""
        file.writeText(corrupt)
        assertFails { mergeAndSaveJsonObject(file, json, buildJsonObject { put("language", "de") }) }
        assertEquals(corrupt, file.readText())
        assertFalse(root.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun initialSaveOnlyAddsExplicitKeys() {
        mergeAndSaveJsonObject(file, json, buildJsonObject { put("language", "de") })
        val saved = json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(setOf("language"), saved.keys)
        assertEquals("de", saved["language"]?.jsonPrimitive?.content)
        assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }
}
