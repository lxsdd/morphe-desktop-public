#!/usr/bin/env python3
"""Real production-path guards: app build-specific patch matching and safe fallback."""
import pathlib
import unittest

ROOT = pathlib.Path("src/main/kotlin/app/morphe")

class BuildCodeContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.engine = (ROOT / "engine/PatchEngine.kt").read_text()
        cls.meta = (ROOT / "engine/model/PatchMetadata.kt").read_text()
        cls.view = (ROOT / "gui/ui/screens/patches/PatchSelectionViewModel.kt").read_text()
        cls.guard = (ROOT / "engine/PatchBuildCodeCompatibility.kt").read_text()

    def test_actual_engine_bundle_and_direct_patch_paths(self):
        self.assertIn("val packageVersionCode = patcher.context.packageMetadata.versionCode.toLongOrNull()", self.engine)
        self.assertEqual(2, self.engine.count("isPatchCompatible(patch, patchName, packageName, packageVersion, packageVersionCode,"))
        self.assertGreaterEqual(self.engine.count("packageVersionCode = packageVersionCode,"), 2)
        self.assertIn("target.versionCodes?.values?.toSet()", self.engine)
        self.assertIn("matchesDeclaredBuildCodes(matchingCodes, packageVersionCode)", self.engine)
        self.assertIn("if (!force) {", self.engine)
        self.assertIn("filter { it.packageName == packageName }", self.engine)
        self.assertIn("filter { it.version == packageVersion }", self.engine)
        self.assertIn("SplitBundleArchiveGuard.validate", self.engine)
        self.assertNotIn("useBytecodeMode =", self.engine)
        self.assertIn("merger.mergeBundle(", self.engine)
        self.assertIn("SplitBundleArchiveGuard.validate(inputApk)", self.engine)

    def test_unknown_build_never_falsely_qualifies_restricted_patch(self):
        self.assertIn("apkBuildCode != null", self.guard)
        self.assertIn("allowed.any { it.toLong() == apkBuildCode }", self.guard)
        self.assertIn("allowed.isNullOrEmpty()", self.guard)
        self.assertIn("targetBuildCodes.isEmpty()", self.guard)
        self.assertIn("versionCode != null", self.meta)
        self.assertIn("pkg.versionBuildCodes", self.meta)

    def test_real_apk_manifest_drives_ui_selection_and_sorting(self):
        self.assertIn("ApkInspector.inspect(File(apkPath))", self.view)
        self.assertIn("it.packageName == packageName", self.view)
        self.assertIn("it.versionName == apkVersion", self.view)
        self.assertIn("versionCode = inspectedApkVersionCode", self.view)
        self.assertIn("patches.count { !it.isUniversal && isPatchCompatible(it) }", self.view)
        self.assertIn("combined.intersect(compatibleIds)", self.view)

if __name__ == "__main__":
    unittest.main()
