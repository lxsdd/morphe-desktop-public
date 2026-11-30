/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat

/**
 * One patch run's conservative, file-only publication checkpoint.
 *
 * The patched bytes are first staged in the destination directory. Neither a
 * changed original, changed bundle, changed existing output nor an aliased
 * destination can be silently replaced. The final rename is atomic where the
 * filesystem supports it, with a same-directory rename fallback.
 *
 * This protects against observed changes between checkpoints. A hostile
 * independent process can still race the final check/rename; it is not a
 * filesystem-level transaction or a replacement for device/signer gates.
 */
internal class SafeApkPublisher private constructor(
    private val config: PatchEngine.Config,
    private val output: File,
    private val originalOutput: FileState?,
    private val protectedInputs: List<Pair<String, FileState>>,
) {
    companion object {
        fun prepare(config: PatchEngine.Config, output: File): SafeApkPublisher {
            requireSafeDestination(config, output)
            val snapshot = FileState.capture(output, allowMissing = true)
            val sources = buildList {
                add("original APK" to config.inputApk)
                config.patchFiles.forEach { add("patch bundle" to it) }
                config.bundleScopes.forEach { add("patch bundle" to it.bundleFile) }
                // The engine itself may generate a missing options file.
                config.optionsFile?.takeIf { it.isFile }?.let { add("patch options" to it) }
                if (!config.unsigned) {
                    config.keystoreDetails?.keyStore?.takeIf { it.isFile }?.let {
                        add("selected signing keystore" to it)
                    }
                }
            }.distinctBy { it.second.canonicalPath }
                .map { (label, file) -> label to requireNotNull(FileState.capture(file)) }
            return SafeApkPublisher(config, output, snapshot, sources)
        }

        private fun requireSafeDestination(config: PatchEngine.Config, output: File) {
            PatchEngine.outputDestinationConflict(config, output)?.let { throw IOException(it) }
        }
    }

    private fun validateUnchanged() {
        requireSafeDestination(config, output)
        val currentOutput = FileState.capture(output, allowMissing = true)
        if (currentOutput != originalOutput) {
            throw IOException("Patched APK output changed while patching; refusing to overwrite it")
        }
        for ((label, expected) in protectedInputs) {
            val current = FileState.capture(expected.path.toFile(), allowMissing = true)
            if (current != expected) {
                throw IOException("$label changed while patching; refusing to publish patched APK")
            }
        }
    }

    /**
     * The optional callback is exclusively a deterministic synthetic-race seam.
     * Production callers never supply it.
     */
    fun publish(rebuiltApk: File, beforeFinalCheck: (() -> Unit)? = null) {
        if (!Files.isRegularFile(rebuiltApk.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Patcher produced no regular output APK")
        }
        val parent = output.absoluteFile.parentFile
            ?: throw IOException("Patched APK destination has no parent directory")
        Files.createDirectories(parent.toPath())
        val parentBefore = DirectoryState.capture(parent)
        val staged = Files.createTempFile(parent.toPath(), ".morphe-publish-", ".apk.tmp")
        try {
            Files.copy(rebuiltApk.toPath(), staged, StandardCopyOption.REPLACE_EXISTING)
            beforeFinalCheck?.invoke()
            validateUnchanged()
            if (DirectoryState.capture(parent) != parentBefore) {
                throw IOException("Patched APK output directory changed while publishing")
            }
            // Stage and destination share a parent. Never truncate the old output
            // in place: a locked Windows destination stays untouched on failure.
            try {
                Files.move(
                    staged,
                    output.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(staged, output.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            // Only our uniquely created scratch entry is eligible for cleanup.
            Files.deleteIfExists(staged)
        }
    }

    private data class DirectoryState(val canonical: String, val fileKey: String?) {
        companion object {
            fun capture(dir: File): DirectoryState {
                if (Files.isSymbolicLink(dir.toPath())) {
                    throw IOException("Refusing redirected patched APK output directory")
                }
                val a = Files.readAttributes(
                    dir.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS,
                )
                if (!a.isDirectory) throw IOException("Patched APK output parent is not a directory")
                return DirectoryState(dir.canonicalPath, a.fileKey()?.toString())
            }
        }
    }

    private data class FileState(
        val path: Path,
        val canonicalPath: String,
        val fileKey: String?,
        val size: Long,
        val modified: java.nio.file.attribute.FileTime,
        val sha256: String,
    ) {
        companion object {
            fun capture(file: File, allowMissing: Boolean = false): FileState? {
                val path = file.toPath()
                if (Files.isSymbolicLink(path)) throw IOException("Refusing symbolic-link patch input/output")
                if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (allowMissing) return null
                    throw IOException("Required patch input is missing: ${file.name}")
                }
                fun attributes() = Files.readAttributes(
                    path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS,
                )
                val before = attributes()
                if (!before.isRegularFile) throw IOException("Expected regular patch file: ${file.name}")
                val md = MessageDigest.getInstance("SHA-256")
                Files.newInputStream(path).use { input ->
                    val bytes = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(bytes)
                        if (count < 0) break
                        md.update(bytes, 0, count)
                    }
                }
                val after = attributes()
                if (before.size() != after.size() ||
                    before.lastModifiedTime() != after.lastModifiedTime() ||
                    before.fileKey() != after.fileKey()
                ) {
                    throw IOException("Patch file changed while being checked: ${file.name}")
                }
                return FileState(
                    path = path, canonicalPath = file.canonicalPath,
                    fileKey = after.fileKey()?.toString(),
                    size = after.size(), modified = after.lastModifiedTime(),
                    sha256 = HexFormat.of().formatHex(md.digest()),
                )
            }
        }
    }
}
