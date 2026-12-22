"""Production-path fail-closed guard for the native Morphe Patcher 2.7 upgrade."""
from pathlib import Path
import unittest

SRC = Path("src/main/kotlin/app/morphe")

def text(path):
    return (SRC / path).read_text(encoding="utf-8")

class Patcher270MigrationContractTest(unittest.TestCase):
    def test_api_bridge_removes_deleted_mode_in_every_engine_cli_path(self):
        engine = text("engine/PatchEngine.kt")
        config = text("engine/config/EngineConfig.kt")
        cli = text("desktop/command/PatchCommand.kt")
        self.assertIn("merger.mergeBundle(", engine)
        self.assertIn("workDir = mergeDir,", engine)
        self.assertIn("obbFiles = merged.obbFiles", engine)
        self.assertIn("obbDirToCleanup = File(mergeDir, \"obb\")", engine)
        self.assertNotIn("cleanupLegacyBundleTmp", engine)
        for value in ("import app.morphe.patcher.dex.BytecodeMode",
                      "useBytecodeMode", "bytecodeMode = config.bytecodeMode"):
            self.assertNotIn(value, engine)
        self.assertNotIn("BytecodeMode", config)
        self.assertIn('val bytecodeMode: String = "STRIP_FAST"', config)  # legacy stored field
        self.assertNotIn("--bytecode-mode", cli)
        self.assertNotIn("BytecodeMode", cli)

    def test_original_split_archive_guard_precedes_merge_and_does_not_target_device(self):
        engine = text("engine/PatchEngine.kt")
        preflight = engine.index("SplitBundleArchiveGuard.validate(inputApk)")
        stage = engine.index("stageSplitBundleInput(inputApk, tempDir)")
        merge = engine.index("merger.mergeBundle(")
        self.assertLess(preflight, stage)
        self.assertLess(stage, merge)
        self.assertNotIn("device =", engine[merge:engine.index("mergedApkToCleanup =", merge)])
        for marker in ("OriginalApkStore.shared.removeVerifiedSourceAfterHistory(",
                       "fileWorkspacePath = File(tempDir, \"workspace\")",
                       "val verifier = if (config.sdkToolsPath != null)",
                       "PatchBundleLoader.loadEach(", "PatchBundleSignerChangedException"):
            if marker == "PatchBundleSignerChangedException":
                self.assertIn(marker, text("engine/patches/PatchResolver.kt"))
            else:
                self.assertIn(marker, engine)

    def test_exact_pins_and_public_build_only(self):
        deps = Path("gradle/libs.versions.toml").read_text(encoding="utf-8")
        self.assertIn('morphe-patcher = "2.9.1"', deps)
        self.assertIn('arsclib = "07bc67108b"', deps)
        self.assertIn('exclude(dependency(".*:morphe-patcher:.*"))', Path("build.gradle.kts").read_text())
        # The strict monotonic release gate handles exact candidate ordering;
        # this structural contract must not pin the previous published beta.
        self.assertRegex(
            Path("gradle.properties").read_text(encoding="utf-8"),
            r"(?m)^version\s*=\s*2\.2\.0-beta\.\d+$",
        )
        wf = Path(".github/workflows/build_pull_request.yml").read_text()
        self.assertIn("test_patcher_270_migration_contract.py", wf)
        self.assertNotIn("actions/upload-artifact", wf)
        rel = Path(".github/workflows/public_preview_delivery.yml").read_text()
        self.assertIn("github.actor == github.repository_owner", rel)
        self.assertIn("CURRENT_PATCHER_VERSION=2.9.1", rel)

    def test_native_signed_bundle_source_path_remains_in_place(self):
        loader = text("engine/patches/PatchBundleLoader.kt")
        compat = text("engine/PatcherCompatibility.kt")
        self.assertIn("PatcherCompatibility.incompatibilityMessage(file)", loader)
        self.assertIn("WorkspaceManager.createShadowCopy(file,", loader)
        self.assertIn("loadPatchesFromJar(setOf(shadowCopy))", loader)
        self.assertIn("requiredPatcherVersion(mpp: File)", compat)
        self.assertIn("PatchBundleManifest.of(mpp)", compat)
        self.assertIn("manifest.requiresNewerPatcher(current)", compat)
        self.assertNotIn("ZipInputStream", compat)

if __name__ == "__main__":
    unittest.main()
