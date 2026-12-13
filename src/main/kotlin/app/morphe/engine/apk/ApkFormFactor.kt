/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine.apk

import app.morphe.patcher.patch.FormFactor
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.DataType
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Backport of the official 2.7 form-factor build inspection to the current qualified
 * 2.5 patcher API. Inspects the *original APK manifest*, never the attached device.
 * Unreadable/ambiguous archives return null and cannot assert a different build.
 */
internal object ApkFormFactor {
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024
    private const val MAX_BASE_MODULE_BYTES = 2L * 1024 * 1024 * 1024
    private const val ID_NAME = 0x01010003
    private const val ID_REQUIRED = 0x0101028e
    private const val WATCH = "android.hardware.type.watch"
    private const val AUTOMOTIVE = "android.hardware.type.automotive"
    private val TV_FEATURES = setOf(
        "android.software.leanback",
        "android.software.leanback_only",
        "android.hardware.type.television",
    )

    /** Only distinguish builds when a source actually declares multiple form factors. */
    fun narrowing(declared: Set<FormFactor>, file: File): FormFactor? =
        if (declared.size <= 1) null else of(file)

    fun of(file: File): FormFactor? {
        if (!file.isFile) return null
        return runCatching {
            val manifest = if (BundleFormats.isBundle(file)) {
                ZipFile(file).use { archive ->
                    val entries = archive.entries().asSequence().filterNot { it.isDirectory }.toList()
                    val chosen = BundleBaseApkSelection.select(entries.map { it.name }) ?: return@use null
                    val base = entries.singleOrNull { it.name == chosen } ?: return@use null
                    if (base.size > MAX_BASE_MODULE_BYTES) return@use null
                    archive.getInputStream(base).use(::readNestedManifest)
                }
            } else {
                ZipFile(file).use { zip ->
                    val entry = zip.getEntry("AndroidManifest.xml") ?: return@use null
                    if (entry.size > MAX_MANIFEST_BYTES) return@use null
                    zip.getInputStream(entry).use(::readManifest)
                }
            }
            manifest?.let(::classify)
        }.getOrNull()
    }

    private fun readNestedManifest(stream: InputStream): AndroidManifestBlock? {
        return ZipInputStream(stream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "AndroidManifest.xml") return@use readManifest(zip)
                zip.closeEntry()
                entry = zip.nextEntry
            }
            null
        }
    }

    private fun readManifest(stream: InputStream): AndroidManifestBlock? {
        val bytes = stream.readNBytes(MAX_MANIFEST_BYTES + 1)
        if (bytes.isEmpty() || bytes.size > MAX_MANIFEST_BYTES) return null
        return AndroidManifestBlock.load(ByteArrayInputStream(bytes))
    }

    /** Mirrors the official 2.7 required-feature and TV-launcher-only decision. */
    internal fun classify(manifest: AndroidManifestBlock): FormFactor {
        val root = manifest.manifestElement ?: return FormFactor.MOBILE
        val requiredFeatures = root.getElements("uses-feature").asSequence()
            .filter { feature ->
                val required = feature.searchAttributeByResourceId(ID_REQUIRED)
                required == null || required.dataType != DataType.BOOLEAN || required.data != 0
            }
            .mapNotNull { it.androidName() }
            .toSet()
        return when {
            WATCH in requiredFeatures -> FormFactor.WEARABLE
            AUTOMOTIVE in requiredFeatures -> FormFactor.AUTOMOTIVE
            requiredFeatures.any { it in TV_FEATURES } -> FormFactor.TV
            manifest.isTvLauncherOnly() -> FormFactor.TV
            else -> FormFactor.MOBILE
        }
    }

    private fun AndroidManifestBlock.isTvLauncherOnly(): Boolean {
        val app = applicationElement ?: return false
        val categories = sequenceOf("activity", "activity-alias")
            .flatMap { app.getElements(it).asSequence() }
            .flatMap { it.getElements("intent-filter").asSequence() }
            .flatMap { it.getElements("category").asSequence() }
            .mapNotNull { it.androidName() }
            .toSet()
        return "android.intent.category.LEANBACK_LAUNCHER" in categories &&
            "android.intent.category.LAUNCHER" !in categories
    }

    private fun ResXmlElement.androidName(): String? =
        searchAttributeByResourceId(ID_NAME)?.dataAsString
}
