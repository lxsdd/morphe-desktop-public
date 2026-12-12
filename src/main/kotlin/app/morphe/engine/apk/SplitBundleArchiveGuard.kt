/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.apk

import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Read-only archive entry preflight before the Patcher 2.7.0 split merger sees a
 * split bundle. This is an additional safety gate, not a replacement for the
 * patcher's own extraction checks and not an APK signer/owner verification.
 */
internal object SplitBundleArchiveGuard {
    private const val MAX_ENTRIES = 8192
    private const val MAX_PATH_LENGTH = 1024

    fun validate(file: File) {
        require(file.isFile && BundleFormats.isBundle(file)) {
            "Expected an existing .apkm/.xapk/.apks bundle"
        }
        ZipFile(file).use { zip ->
            val seen = HashSet<String>()
            val entries = zip.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                require(count <= MAX_ENTRIES) { "Split archive contains too many entries" }
                val path = entry.name
                require(path.isNotBlank() && path.length <= MAX_PATH_LENGTH) {
                    "Split archive entry has an invalid length"
                }
                require(!path.startsWith('/') && '\\' !in path && '\u0000' !in path) {
                    "Split archive entry has an unsafe absolute or Windows path"
                }
                // Directories use one trailing separator, not an empty segment.
                val relative = if (entry.isDirectory) path.dropLast(1) else path
                require(relative.isNotEmpty()) { "Empty split archive directory" }
                val parts = relative.split('/')
                require(parts.none { part ->
                    part.isEmpty() || part == "." || part == ".." ||
                        ':' in part || part.endsWith('.') || part.endsWith(' ') ||
                        part.any { it.code < 0x20 }
                }) {
                    "Split archive entry contains traversal, aliases or controls"
                }
                require(seen.add(relative.lowercase(Locale.ROOT))) {
                    "Split archive contains duplicate or case-colliding paths"
                }
            }
            require(count > 0) { "Empty split archive" }
        }
    }
}
