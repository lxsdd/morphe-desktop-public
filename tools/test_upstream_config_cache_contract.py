#!/usr/bin/env python3
"""Fail-closed source path regression for upstream persistence and metadata memoization."""
from pathlib import Path
import unittest

ENGINE = Path("src/main/kotlin/app/morphe/engine/config/EngineConfigRepository.kt")
GUI = Path("src/main/kotlin/app/morphe/gui/data/repository/ConfigRepository.kt")
MULTI = Path("src/main/kotlin/app/morphe/engine/MultiSourceLoader.kt")
CATALOG = Path("src/main/kotlin/app/morphe/engine/patches/SupportedAppCatalog.kt")
SOURCES = Path("src/main/kotlin/app/morphe/gui/util/EnabledSourcesLoader.kt")
EVIDENCE = Path("src/main/kotlin/app/morphe/gui/ui/screens/home/VerifiedUpdateEvidence.kt")
SPLIT_GUARD = Path("src/main/kotlin/app/morphe/engine/apk/SplitBundleArchiveGuard.kt")
PATCH_ENGINE = Path("src/main/kotlin/app/morphe/engine/PatchEngine.kt")
VERSIONS = Path("gradle/libs.versions.toml")


class SafeUpstreamPortContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.engine = ENGINE.read_text(encoding="utf-8")
        cls.gui = GUI.read_text(encoding="utf-8")
        cls.multi = MULTI.read_text(encoding="utf-8")
        cls.catalog = CATALOG.read_text(encoding="utf-8")
        cls.loader = SOURCES.read_text(encoding="utf-8")
        cls.evidence = EVIDENCE.read_text(encoding="utf-8")
        cls.split_guard = SPLIT_GUARD.read_text(encoding="utf-8")
        cls.patch_engine = PATCH_ENGINE.read_text(encoding="utf-8")
        cls.versions = VERSIONS.read_text(encoding="utf-8")

    def test_gui_and_engine_merge_never_truncate_or_replace_corrupt_config(self):
        for marker in (
            "private val sharedConfigFileWriteLock = Any()",
            "synchronized(sharedConfigFileWriteLock)",
            "json.parseToJsonElement(configFile.readText()).jsonObject",
            "Files.createTempFile(",
            "stream.fd.sync()",
            "StandardCopyOption.ATOMIC_MOVE",
            "StandardCopyOption.REPLACE_EXISTING",
            "catch (_: AtomicMoveNotSupportedException)",
            "Files.deleteIfExists(temp)",
        ):
            self.assertIn(marker, self.engine)
        self.assertNotIn("configFile.writeText(mergedJson)", self.engine)
        self.assertNotIn("getOrDefault(JsonObject(emptyMap()))", self.engine)
        self.assertLess(self.engine.index("stream.fd.sync()"), self.engine.index("Files.move("))
        self.assertIn("mergeAndSaveJsonObject(configFile, json, guiObj)", self.gui)
        self.assertIn("mergeAndSaveJsonObject(configFile, json, engineObj)", self.engine)

    def test_gui_startup_migration_load_is_serialized(self):
        self.assertIn("private val loadMutex = Mutex()", self.gui)
        self.assertIn("loadMutex.withLock {", self.gui)
        self.assertIn("cachedConfig?.let { return@withLock it }", self.gui)
        self.assertLess(self.gui.index("loadMutex.withLock {"), self.gui.index("ConfigMigration.runIfNeeded()"))
        self.assertIn("in-memory defaults only", self.gui)

    def test_cache_verifies_actual_bundle_bytes_and_preflight(self):
        for marker in (
            'MessageDigest.getInstance("SHA-256")',
            "ConcurrentHashMap<String, ParsedBundle>()",
            "fun metadataOf(source: LoadedSource)",
            "fun cachedMetadata(file: File)",
            "contentFingerprint(input.patchFile)",
            "contentFingerprint(tempCopy)",
            "ParsedBundle(fingerprint, patches)",
            "parsedCache.remove(input.sourceId)",
        ):
            self.assertIn(marker, self.multi)
        self.assertIn("MultiSourceLoader.cachedMetadata(patchFile)", self.catalog)
        self.assertIn("val indexedMetadata = loaded.perSource.map { src ->", self.loader)
        self.assertIn("src to MultiSourceLoader.metadataOf(src)", self.loader)
        self.assertIn("src.patches.zip(metadata)", self.loader)
        self.assertIn("loaded.allPatches.map { metadataByPatch.getValue(it) }", self.loader)
        self.assertNotIn("src.sourceId to src.patches.map { it.toMetadata() }", self.loader)
        self.assertIn("source.isSuccess && it.patches === source.patches", self.multi)
        self.assertLess(
            self.multi.index("PatcherCompatibility.incompatibilityMessage(input.patchFile)"),
            self.multi.index("parsedCache[input.sourceId]?.takeIf"),
        )

    def test_patch_update_evidence_remains_app_scoped_and_three_state(self):
        self.assertIn("sources.any { it.checkComplete && it.relevantChanges }", self.evidence)
        self.assertIn("sources.isNotEmpty() && sources.all { it.checkComplete }", self.evidence)
        self.assertIn("info.metadataResolution != UpdateMetadataResolution.READY", self.evidence)

    def test_split_archive_path_guard_before_real_patcher_merger(self):
        self.assertIn("internal object SplitBundleArchiveGuard", self.split_guard)
        self.assertIn("ZipFile(file).use { zip ->", self.split_guard)
        for marker in (
            "MAX_ENTRIES = 8192",
            "MAX_PATH_LENGTH = 1024",
            "part == \"..\"",
            "part == \".\"",
            "part.isEmpty()",
            "seen.add(relative.lowercase(Locale.ROOT))",
            "entry.isDirectory",
        ):
            self.assertIn(marker, self.split_guard)
        self.assertIn("SplitBundleArchiveGuard.validate(inputApk)", self.patch_engine)
        self.assertLess(
            self.patch_engine.index("SplitBundleArchiveGuard.validate(inputApk)"),
            self.patch_engine.index("val stagedBundle = stageSplitBundleInput(inputApk, tempDir)"),
        )
        self.assertLess(
            self.patch_engine.index("SplitBundleArchiveGuard.validate(inputApk)"),
            self.patch_engine.index("val merger = ApkMerger("),
        )

    def test_patcher_270_is_a_qualified_arsclib_and_real_merge_api_pair(self):
        # The previous 2.5 version freeze cannot remain after an intentional
        # and CI-validated 2.7 API migration. Fail closed on partial upgrades.
        self.assertIn('morphe-patcher = "2.7.0"', self.versions)
        self.assertIn('arsclib = "e016e76dcc"', self.versions)
        self.assertNotIn('morphe-patcher = "2.5.0"', self.versions)
        self.assertIn("merger.mergeBundle(", self.patch_engine)
        self.assertNotIn("useBytecodeMode", self.patch_engine)
        self.assertIn("SplitBundleArchiveGuard.validate(inputApk)", self.patch_engine)


if __name__ == "__main__":
    unittest.main()
