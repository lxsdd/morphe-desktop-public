/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine.apk

import app.morphe.engine.model.CompatiblePackage
import app.morphe.engine.model.PatchMetadata
import app.morphe.engine.model.forBuildIn
import app.morphe.engine.model.splitsBuildsOf
import app.morphe.patcher.patch.FormFactor
import com.reandroid.app.AndroidManifest
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ApkFormFactorTest {
    private val dir = Files.createTempDirectory("morphe-build-form-factor").toFile()

    @AfterTest
    fun cleanUp() { dir.deleteRecursively() }

    private fun manifest(
        feature: String? = null,
        required: Boolean? = null,
        launchers: List<String> = emptyList(),
    ) = AndroidManifestBlock().apply {
        setPackageName("com.example")
        versionCode = 1
        versionName = "1.0"
        feature?.let { name ->
            manifestElement.newElement(AndroidManifest.TAG_uses_feature).apply {
                getOrCreateAndroidAttribute(AndroidManifest.NAME_name, AndroidManifest.ID_name)
                    .setDataAsString(name)
                required?.let { flag ->
                    getOrCreateAndroidAttribute("required", 0x0101028e).setValueAsBoolean(flag)
                }
            }
        }
        if (launchers.isNotEmpty()) {
            val filter = getOrCreateApplicationElement()
                .newElement(AndroidManifest.TAG_activity)
                .newElement(AndroidManifest.TAG_intent_filter)
            launchers.forEach { category ->
                filter.newElement(AndroidManifest.TAG_category)
                    .getOrCreateAndroidAttribute(AndroidManifest.NAME_name, AndroidManifest.ID_name)
                    .setDataAsString(category)
            }
        }
        refreshFull()
    }

    private fun zip(file: File, vararg entries: Pair<String, ByteArray>): File {
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private fun apk(name: String, data: AndroidManifestBlock): File =
        zip(File(dir, name), "AndroidManifest.xml" to data.bytes)

    @Test
    fun `required device features distinguish genuine builds`() {
        assertEquals(FormFactor.MOBILE, ApkFormFactor.of(apk("phone.apk", manifest())))
        assertEquals(FormFactor.TV, ApkFormFactor.of(apk("tv.apk", manifest("android.software.leanback"))))
        assertEquals(FormFactor.WEARABLE, ApkFormFactor.of(apk("watch.apk", manifest("android.hardware.type.watch"))))
        assertEquals(FormFactor.AUTOMOTIVE, ApkFormFactor.of(apk("car.apk", manifest("android.hardware.type.automotive"))))
    }

    @Test
    fun `optional TV feature remains mobile unless launcher is TV-only`() {
        assertEquals(FormFactor.MOBILE, ApkFormFactor.of(
            apk("optional.apk", manifest("android.software.leanback", false,
                listOf("android.intent.category.LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER")))
        ))
        assertEquals(FormFactor.TV, ApkFormFactor.of(
            apk("leanback-only.apk", manifest("android.software.leanback", false,
                listOf("android.intent.category.LEANBACK_LAUNCHER")))
        ))
    }

    @Test
    fun `split archive uses its unique base APK and not an arbitrary split`() {
        val split = apk("split.apk", manifest())
        val tv = apk("source-tv.apk", manifest("android.software.leanback"))
        val archive = zip(File(dir, "bundle.apkm"),
            "split_config.arm64_v8a.apk" to split.readBytes(),
            "base.apk" to tv.readBytes())
        assertEquals(FormFactor.TV, ApkFormFactor.of(archive))
    }

    @Test
    fun `invalid or ambiguous archives never guess a build class`() {
        assertNull(ApkFormFactor.of(File(dir, "missing.apk")))
        assertNull(ApkFormFactor.of(zip(File(dir, "empty.apk"))))
        val bad = zip(File(dir, "ambiguous.apkm"),
            "base.apk" to byteArrayOf(1, 2), "splits/base.apk" to byteArrayOf(3, 4))
        assertNull(ApkFormFactor.of(bad))
        assertNull(ApkFormFactor.narrowing(setOf(FormFactor.MOBILE, FormFactor.TV), bad))
    }

    @Test
    fun `no source-level build split never causes a new APK read`() {
        val missing = File(dir, "not-present.apk")
        assertNull(ApkFormFactor.narrowing(emptySet(), missing))
        assertNull(ApkFormFactor.narrowing(setOf(FormFactor.TV), missing))
    }
    @Test
    fun `one split source does not strip independently declared phone or TV patches`() {
        val pkg = "com.example"
        fun patch(name: String, vararg factors: FormFactor) = PatchMetadata(
            name = name,
            compatiblePackages = factors.map { factor ->
                CompatiblePackage(name = pkg, versions = listOf("1.0"), formFactor = factor)
            },
        )
        val mobile = patch("mobile", FormFactor.MOBILE)
        val television = patch("tv", FormFactor.TV)
        val mixed = listOf(mobile, television)
        val televisionOnly = listOf(television)
        val mobileOnly = listOf(mobile)
        assertEquals(true, mixed.splitsBuildsOf(pkg))
        assertEquals(false, televisionOnly.splitsBuildsOf(pkg))
        assertEquals(false, mobileOnly.splitsBuildsOf(pkg))
        val narrowed = listOf(mixed, televisionOnly, mobileOnly).forBuildIn(
            pkg, apk("multi-source-mobile.apk", manifest()),
        )
        assertEquals(listOf("mobile"), narrowed[0].map { it.name })
        assertEquals(listOf("tv"), narrowed[1].map { it.name })
        assertEquals(listOf("mobile"), narrowed[2].map { it.name })
    }

    @Test
    fun `no source split cannot trigger an APK read or cross-source trim`() {
        val pkg = "com.example"
        val phone = PatchMetadata("phone", compatiblePackages = listOf(
            CompatiblePackage(name = pkg, formFactor = FormFactor.MOBILE),
        ))
        val tv = PatchMetadata("tv", compatiblePackages = listOf(
            CompatiblePackage(name = pkg, formFactor = FormFactor.TV),
        ))
        val sources = listOf(listOf(phone), listOf(tv))
        assertEquals(sources, sources.forBuildIn(pkg, File(dir, "absent.apk")))
    }

    @Test
    fun `TV archive narrows one splitting source but preserves un-split TV source`() {
        val pkg = "com.example"
        fun patch(name: String, factor: FormFactor) = PatchMetadata(
            name = name, compatiblePackages = listOf(
                CompatiblePackage(name = pkg, formFactor = factor),
            ),
        )
        val mixed = listOf(patch("phone", FormFactor.MOBILE), patch("tv", FormFactor.TV))
        val separate = listOf(patch("independent-tv", FormFactor.TV))
        val inputs = listOf(mixed, separate)
        val narrowed = inputs.forBuildIn(pkg,
            apk("multi-source-tv.apk", manifest("android.software.leanback")))
        assertEquals(listOf("tv"), narrowed[0].map { it.name })
        assertEquals(listOf("independent-tv"), narrowed[1].map { it.name })
        assertEquals(inputs, inputs.forBuildIn(pkg, File(dir, "unreadable.apk")))
    }
}
