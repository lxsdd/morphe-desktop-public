"""Production-path regressions for upstream APK form-factor build isolation."""
from pathlib import Path
import unittest

SRC = Path("src/main/kotlin/app/morphe")
def read(rel): return (SRC / rel).read_text(encoding="utf-8")

class BuildFormFactorContractTest(unittest.TestCase):
    def test_real_original_apk_manifest_decides_build_without_device_guess(self):
        factor = read("engine/apk/ApkFormFactor.kt")
        for marker in ("BundleBaseApkSelection.select(", "AndroidManifestBlock.load(",
            "MAX_MANIFEST_BYTES", "android.hardware.type.watch",
            "android.hardware.type.automotive", "android.software.leanback",
            "android.intent.category.LEANBACK_LAUNCHER",
            "if (declared.size <= 1) null else of(file)", "return runCatching {"):
            self.assertIn(marker, factor)
        self.assertNotIn("AdbManager", factor)
        self.assertNotIn("getConnectedDevices", factor)

    def test_engine_never_bypasses_different_build_even_when_forced(self):
        engine = read("engine/PatchEngine.kt")
        extensions = read("engine/patches/PatchExtensions.kt")
        for marker in ("val sourceBuildFactors = loadedBundles.map { it.patches.formFactorsOf(packageName) }",
            "sourceBuildFactors.firstOrNull { it.size > 1 }",
            "config.patches.formFactorsOf(packageName)",
            "formFactor = buildFormFactor.takeIf { sourceBuildFactors[i].size > 1 },",
            "formFactor = ApkFormFactor.narrowing(",
            "if (!patch.appliesToFormFactor(packageName, formFactor))",
            "matchesDeclaredBuildCodes(", "SplitBundleArchiveGuard.validate(inputApk)",
            "OriginalApkStore.shared.removeVerifiedSourceAfterHistory("):
            self.assertIn(marker, engine)
        self.assertIn("entries.any { it.formFactor == null || it.formFactor == formFactor }",
                      extensions)
        self.assertNotIn("allLoadedPatches.formFactorsOf(packageName)", engine)
        self.assertNotIn("formFactor = buildFormFactor,", engine)
        function = engine.split("private fun isPatchCompatible(", 1)[1]
        self.assertLess(function.index("if (!patch.appliesToFormFactor(packageName, formFactor))"),
                        function.index("if (!force) {"))

    def test_home_and_saved_choices_remain_build_specific(self):
        meta = read("engine/model/PatchMetadata.kt")
        select = read("gui/ui/screens/patches/PatchSelectionViewModel.kt")
        home = read("gui/ui/screens/home/HomeViewModel.kt")
        prefs = read("engine/options/PatchPreferencesRepository.kt")
        seen = read("gui/data/repository/SeenPatchesRepository.kt")
        for marker in ("fun PatchMetadata.forBuild(", "fun List<PatchMetadata>.forBuildIn(",
            "fun List<PatchMetadata>.splitsBuildsOf(", "fun Collection<List<PatchMetadata>>.forBuildIn("):
            self.assertIn(marker, meta)
        self.assertIn("availableSources.forBuildIn(", home)
        self.assertIn("candidateSources.forBuildIn(", home)
        self.assertIn("loadedBundles.map { it.patches }.forBuildIn(packageName, File(apkPath))", select)
        self.assertIn("loadedBundles.zip(bySource)", select)
        self.assertNotIn("loadedBundles.flatMap { it.patches }.formFactorsOf(packageName)", select)
        self.assertIn("otherBuildPatchesByBundle", select)
        self.assertIn("keeping = otherBuildPatches", select)
        self.assertIn("existing?.patches.orEmpty().filterKeys { it in keeping }", prefs)
        self.assertIn("sources[sourceName] = (patchNames + previous).sorted()", seen)

    def test_qualified_patcher_270_and_no_paid_ci(self):
        deps = Path("gradle/libs.versions.toml").read_text(encoding="utf-8")
        workflow = Path(".github/workflows/build_pull_request.yml").read_text(encoding="utf-8")
        self.assertIn('morphe-patcher = "2.9.1-dev.8"', deps)
        self.assertIn("test_upstream_build_form_factor_contract.py", workflow)
        self.assertNotIn("actions/upload-artifact", workflow)
        # The public release gate independently requires the candidate to be
        # newer than the latest published beta. Never freeze native CI to
        # the previous release number when preparing an unreleased candidate.
        self.assertRegex(
            Path("gradle.properties").read_text(encoding="utf-8"),
            r"(?m)^version\s*=\s*2\.2\.0-beta\.\d+$",
        )


    def test_compose_113_bootstrap_pins_all_six_native_skiko_runtimes(self):
        gradle = Path("build.gradle.kts").read_text(encoding="utf-8")
        generator = Path("buildSrc/src/main/java/app/morphe/tasks/GenerateBootstrapConstantsTask.java").read_text(encoding="utf-8")
        loader = read("engine/BootstrapDownloader.kt")
        self.assertIn('val skikoPlatformRuntimes = configurations.create("skikoPlatformRuntimes")', gradle)
        self.assertIn("isTransitive = false", gradle)
        self.assertIn("artifactFiles.from(bootstrapDependencies, skikoPlatformRuntimes)", gradle)
        self.assertIn("skikoVersion.set(provider { composeSkikoVersion })", gradle)
        for platform in (
            "macos-x64", "macos-arm64", "linux-x64",
            "linux-arm64", "windows-x64", "windows-arm64",
        ):
            self.assertIn('"' + platform + '"', gradle)
            self.assertIn('"skiko-awt-runtime-' + platform + '"', generator)
        self.assertIn("BootstrapConstants.SKIKO_HASHES[targetName]", loader)
        self.assertIn("expectedHash = skikoHash", loader)
        self.assertNotIn("artifactFiles.from(bootstrapDependencies)\n", gradle)
        self.assertNotIn("actions/upload-artifact", Path(".github/workflows/build_pull_request.yml").read_text())

    def test_material_113_sliders_keep_controlled_value_and_snapping(self):
        slider = read("gui/ui/components/MorpheSliderOptions.kt")
        for marker in (
            "SliderState(value.coerceIn(min, max), steps, min..max)",
            "state.value = value.coerceIn(min, max)",
            "Slider(\n            state = state,",
            "RangeSliderState(safeRange.start, safeRange.endInclusive, steps, min..max)",
            "state.startValue = safeRange.start",
            "state.endValue = safeRange.endInclusive",
            "RangeSlider(\n            state = state,",
            "onValueChange(snapToStep(newVal, min, max, step))",
            "onValueChange(adjustedStart..adjustedEnd)",
        ):
            self.assertIn(marker, slider)
        self.assertNotIn("Slider(\n            value =", slider)
        self.assertNotIn("RangeSlider(\n            value =", slider)

    def test_quick_history_is_persisted_before_success_navigation(self):
        quick = read("gui/ui/screens/quick/QuickPatchViewModel.kt")
        callback = quick.split("patchResult.fold(", 1)[1].split(
            "private suspend fun recordSeenPatches(", 1
        )[0]
        self.assertLess(callback.index("val saved = recordPatchedApp("),
                        callback.index("phase = QuickPatchPhase.COMPLETED"))
        self.assertIn("catch (e: CancellationException)", callback)
        self.assertIn("Patched APK saved, but seen-patch cache could not update", callback)

    def test_patch_listing_uses_single_workspace_shadow_copy(self):
        service = read("gui/util/PatchService.kt")
        loader = read("engine/patches/PatchBundleLoader.kt")
        listing = service.split("suspend fun listPatches(", 1)[1].split(
            "suspend fun patch(", 1
        )[0]
        self.assertIn("PatchBundleLoader.loadFlat(listOf(patchFile))", listing)
        self.assertNotIn("File.createTempFile(", listing)
        self.assertNotIn("patchFile.copyTo(", listing)
        self.assertIn("WorkspaceManager.createShadowCopy(file,", loader)
        self.assertIn("PatcherCompatibility.incompatibilityMessage(file)", loader)

    def test_patch_history_records_only_executed_source_bytes(self):
        engine = read("engine/PatchEngine.kt")
        sources = read("engine/PatchHistorySourceProof.kt")
        quick = read("gui/ui/screens/quick/QuickPatchViewModel.kt")
        service = read("gui/util/PatchService.kt")
        copies = read("gui/util/VerifiedPatchBundleCopies.kt")
        expert = read("gui/ui/screens/patching/PatchingViewModel.kt")
        for marker in (
            "verifyHistorySourceInputs(",
            "patchHistoryCompletion(",
            "historyWriteFailure =",
        ):
            self.assertIn(marker, engine)
        self.assertIn("FileChecksum.sha256(file)", sources)
        self.assertIn("snapshots.size != patchFiles.size", sources)
        self.assertIn("expectedPatchBundleDigests = sourceSnapshotsForRun.map", quick)
        self.assertIn("recordHistory = false", quick)
        self.assertIn("sourceSnapshotsForRun,", quick)
        self.assertIn("verifiedPatchBundleCopies(patchFiles, expectedPatchBundleDigests)", service)
        self.assertIn("FileChecksum.sha256(copy)", copies)
        self.assertIn("captureRepatchSourceSnapshot(", expert)

if __name__ == "__main__":
    unittest.main()
