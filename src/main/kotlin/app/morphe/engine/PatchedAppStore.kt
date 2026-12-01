/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import app.morphe.engine.model.PatchedAppRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException

/** Persistent JSON store protected against concurrent writes by cooperating processes. */
class PatchedAppStore(
    private val file: File = File(MorpheData.root, FILE_NAME),
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val mutex = Mutex()
    private var cache: List<PatchedAppRecord>? = null
    /** Exact disk text observed with [cache]; stale writers must not overwrite it. */
    private var loadedDiskText: String? = null

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Flow emitting whenever records are added, updated, or deleted. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    /** Returns all records, ordered most-recently-patched first. */
    suspend fun getAll(): List<PatchedAppRecord> = withContext(Dispatchers.IO) {
        mutex.withLock { load() }
    }

    /** Returns the record for [packageName], or null if not found. */
    suspend fun get(packageName: String): PatchedAppRecord? = withContext(Dispatchers.IO) {
        mutex.withLock { load().firstOrNull { it.packageName == packageName } }
    }

    /** Inserts or updates [record] for its package. */
    suspend fun upsert(record: PatchedAppRecord): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val others = load().filterNot { it.packageName == record.packageName }
            persist(listOf(record) + others)
        }
        _changes.tryEmit(Unit)
    }

    /** Deletes the record for [packageName] if present. */
    suspend fun delete(packageName: String): Unit = withContext(Dispatchers.IO) {
        val changed = mutex.withLock {
            val remaining = load().filterNot { it.packageName == packageName }
            if (remaining.size != cache?.size) {
                persist(remaining)
                true
            } else {
                false
            }
        }
        if (changed) _changes.tryEmit(Unit)
    }

    private fun load(): List<PatchedAppRecord> {
        cache?.let { return it }
        // Never interpret unreadable or damaged history as a new empty store:
        // an ensuing upsert/delete could permanently overwrite user provenance.
        val diskText = try {
            if (file.exists()) file.readText() else null
        } catch (e: Exception) {
            throw IllegalStateException(
                "Patched-app history cannot be read; original file preserved at ${file.absolutePath}.",
                e,
            )
        }
        val records = if (diskText != null) {
            try {
                val stored = json.decodeFromString<StoreFile>(diskText)
                require(stored.version == SCHEMA_VERSION) {
                    "Unsupported patched-app history schema ${stored.version}; expected $SCHEMA_VERSION"
                }
                stored.records
            } catch (e: Exception) {
                throw IllegalStateException(
                    "Patched-app history is damaged or uses an unsupported schema; " +
                        "original file preserved at ${file.absolutePath}.",
                    e,
                )
            }
        } else emptyList()
        loadedDiskText = diskText
        cache = records
        return records
    }

    private fun persist(records: List<PatchedAppRecord>) {
        // Keep this sidecar across writes. Locking the replaceable JSON inode
        // itself would let another process lock its old, unlinked inode.
        val content = json.encodeToString(StoreFile.serializer(), StoreFile(SCHEMA_VERSION, records))
        val parent = file.absoluteFile.parentFile.toPath()
        Files.createDirectories(parent)
        val lockPath = parent.resolve("${file.name}.lock")
        FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val lock = try {
                channel.tryLock() ?: throw IllegalStateException(
                    "Patched-app history is busy in another desktop instance; no changes were saved."
                )
            } catch (e: OverlappingFileLockException) {
                throw IllegalStateException(
                    "Patched-app history is busy in another desktop instance; no changes were saved.",
                    e,
                )
            }
            lock.use {
                val tmp = Files.createTempFile(parent, "${file.name}.", ".tmp")
                try {
                    Files.writeString(tmp, content)
                    // Compare while holding the OS lock, not before: otherwise
                    // two processes can pass the same check and lose an update.
                    val currentDiskText = if (file.exists()) file.readText() else null
                    if (currentDiskText != loadedDiskText) {
                        throw ConcurrentModificationException(
                            "Patched-app history changed since it was loaded; no changes were saved. " +
                                "Restart Morphe Desktop to reload the latest history."
                        )
                    }
                    try {
                        Files.move(
                            tmp, file.toPath(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        // Only unsupported atomic moves qualify for this fallback.
                        Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                    loadedDiskText = content
                    cache = records
                } finally {
                    runCatching { Files.deleteIfExists(tmp) }
                }
            }
        }
    }

     loadedDiskText = content
            cache = records
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    @Serializable
    private data class StoreFile(
        val version: Int = SCHEMA_VERSION,
        val records: List<PatchedAppRecord> = emptyList(),
    )

    companion object {
        const val FILE_NAME = "patched-apps.json"

        /** Current schema version of the persistent records file. */
        const val SCHEMA_VERSION = 1

        /** Shared singleton instance using the default storage location. */
        val shared: PatchedAppStore by lazy { PatchedAppStore() }
    }
}
