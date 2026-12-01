/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import app.morphe.engine.model.PatchedAppRecord
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatchedAppStoreTest {

    private val tmpDir: File = Files.createTempDirectory("morphe-store-test").toFile()
    private val storeFile: File get() = File(tmpDir, PatchedAppStore.FILE_NAME)
    private fun newStore() = PatchedAppStore(storeFile)

    @AfterTest
    fun cleanup() {
        tmpDir.deleteRecursively()
    }

    private fun record(pkg: String, apkVersion: String = "1.0", patchedAt: Long = 1L) =
        PatchedAppRecord(
            packageName = pkg,
            displayName = pkg.substringAfterLast('.'),
            apkVersion = apkVersion,
            inputApkPath = "/in/$pkg.apk",
            outputApkPath = "/out/$pkg-patched.apk",
            patchedAt = patchedAt,
            patchedWithMorpheVersion = "test",
        )

    @Test
    fun `empty when no file exists`() = runBlocking {
        assertEquals(emptyList(), newStore().getAll())
        assertNull(newStore().get("com.whatever"))
    }

    @Test
    fun `upsert then read back`() = runBlocking {
        val store = newStore()
        store.upsert(record("com.a"))
        assertEquals(1, store.getAll().size)
        assertEquals("com.a", store.get("com.a")?.packageName)
        assertNull(store.get("com.missing"))
    }

    @Test
    fun `upsert replaces the record for the same package`() = runBlocking {
        val store = newStore()
        store.upsert(record("com.a", apkVersion = "1.0"))
        store.upsert(record("com.a", apkVersion = "2.0"))
        val all = store.getAll()
        assertEquals(1, all.size)
        assertEquals("2.0", all.single().apkVersion)
    }

    @Test
    fun `most recently upserted comes first`() = runBlocking {
        val store = newStore()
        store.upsert(record("com.a"))
        store.upsert(record("com.b"))
        assertEquals("com.b", store.getAll().first().packageName)
    }

    @Test
    fun `delete removes the record`() = runBlocking {
        val store = newStore()
        store.upsert(record("com.a"))
        store.delete("com.a")
        assertTrue(store.getAll().isEmpty())
    }

    @Test
    fun `records persist across store instances`() = runBlocking {
        PatchedAppStore(storeFile).upsert(record("com.a"))
        // Verify fresh store instance reads persisted file.
        assertEquals("com.a", PatchedAppStore(storeFile).get("com.a")?.packageName)
    }

    @Test
    fun `corrupt history cannot be read overwritten or deleted implicitly`() = runBlocking {
        storeFile.parentFile.mkdirs()
        val damaged = "{ not valid json "
        storeFile.writeText(damaged)
        val store = newStore()
        assertFailsWith<IllegalStateException> { store.getAll() }
        assertFailsWith<IllegalStateException> { store.upsert(record("com.a")) }
        assertFailsWith<IllegalStateException> { store.delete("com.a") }
        assertEquals(damaged, storeFile.readText())
        assertFailsWith<IllegalStateException> { newStore().getAll() }
    }

    @Test
    fun `write failure propagates without phantom success or losing cached records`() = runBlocking {
        val blockingFile = File(tmpDir, "not-a-directory").apply { writeText("keep") }
        val store = PatchedAppStore(File(blockingFile, "patched-apps.json"))
        assertEquals(emptyList(), store.getAll())
        assertFailsWith<java.io.IOException> { store.upsert(record("com.a")) }
        assertTrue(store.getAll().isEmpty())
        assertEquals("keep", blockingFile.readText())
    }

    @Test
    fun `temporary filename collision never destroys unrelated user file`() = runBlocking {
        val neighbor = File(tmpDir, "${PatchedAppStore.FILE_NAME}.tmp")
            .apply { writeText("do not overwrite") }
        val store = newStore()
        store.upsert(record("com.a"))
        assertEquals("do not overwrite", neighbor.readText())
        assertEquals("com.a", newStore().getAll().single().packageName)
    }
    @Test
    fun `parallel store instances cannot silently overwrite one another's updates`() = runBlocking {
        val first = newStore()
        first.upsert(record("com.original"))
        val second = newStore()
        second.upsert(record("com.other"))
        assertFailsWith<java.util.ConcurrentModificationException> {
            first.upsert(record("com.stale"))
        }
        assertEquals(
            setOf("com.original", "com.other"),
            newStore().getAll().map { it.packageName }.toSet(),
        )
    }

    @Test
    fun `unsupported future history schema is preserved instead of downgraded`() = runBlocking {
        newStore().upsert(record("com.a"))
        val original = storeFile.readText()
        val future = original.replaceFirst("\"version\": 1", "\"version\": 999")
        assertTrue(future != original)
        storeFile.writeText(future)
        val store = newStore()
        assertFailsWith<IllegalStateException> { store.getAll() }
        assertFailsWith<IllegalStateException> { store.upsert(record("com.b")) }
        assertEquals(future, storeFile.readText())
    }

    @Test
    fun `history created after one instance loaded empty is not replaced`() = runBlocking {
        val stale = newStore()
        assertTrue(stale.getAll().isEmpty())
        val fresh = newStore()
        fresh.upsert(record("com.new"))
        assertFailsWith<java.util.ConcurrentModificationException> {
            stale.upsert(record("com.other"))
        }
        assertEquals("com.new", newStore().getAll().single().packageName)
    }

    @Test
    fun `sidecar OS lock refuses competing writer and retains history bytes`() = runBlocking {
        val store = newStore()
        store.upsert(record("com.original"))
        val before = storeFile.readText()
        val lockFile = File(tmpDir, "${storeFile.name}.lock")
        assertTrue(lockFile.isFile)
        FileChannel.open(lockFile.toPath(), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                val blocked = newStore()
                val error = assertFailsWith<IllegalStateException> {
                    blocked.upsert(record("com.blocked"))
                }
                assertTrue(error.message.orEmpty().contains("another desktop instance"))
                assertEquals(before, storeFile.readText())
                assertEquals("com.original", blocked.getAll().single().packageName)
            }
        }
        val fresh = newStore()
        fresh.upsert(record("com.after-unlock"))
        assertEquals(
            setOf("com.original", "com.after-unlock"),
            newStore().getAll().map { it.packageName }.toSet(),
        )
        assertTrue(lockFile.isFile)
    }

    @Test
    fun `stale delete fails even after different process releases lock`() = runBlocking {
        val stale = newStore()
        stale.upsert(record("com.original"))
        val fresh = newStore()
        fresh.upsert(record("com.new"))
        assertFailsWith<java.util.ConcurrentModificationException> {
            stale.delete("com.original")
        }
        assertEquals(
            setOf("com.original", "com.new"),
            newStore().getAll().map { it.packageName }.toSet(),
        )
    }

}
