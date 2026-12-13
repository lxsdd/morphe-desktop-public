"""Synthetic, fail-closed checks for owner-approved PUBLIC preview delivery."""
import pathlib
import unittest

WORKFLOW = pathlib.Path(".github/workflows/public_preview_delivery.yml")


class PublicPreviewDeliveryContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = WORKFLOW.read_text(encoding="utf-8")

    def test_no_automatic_release(self):
        self.assertIn("types: [labeled]", self.source)
        self.assertIn("github.event.action == 'labeled'", self.source)
        self.assertIn("github.event.label.name == 'morphe-public-preview-approved'", self.source)
        self.assertIn("github.actor == github.repository_owner", self.source)
        self.assertNotIn("workflow_dispatch:", self.source)

    def test_public_source_provenance_only(self):
        self.assertIn("github.repository == 'lxsdd/morphe-desktop-public'", self.source)
        self.assertIn("github.event.pull_request.head.repo.full_name == github.repository", self.source)
        self.assertIn("github.event.pull_request.base.ref == 'main'", self.source)
        self.assertIn("python tools/verify_public_beta_source_manifest.py", self.source)
        self.assertNotIn("morphe-desktop-custom", self.source)
        self.assertNotIn("actions/upload-artifact", self.source)

    def test_source_SHA_and_four_required_public_jobs(self):
        self.assertIn("ref: ${{ github.event.pull_request.head.sha }}", self.source)
        self.assertIn("head_sha=$sha", self.source)
        for name in (
            "Source and tests (ubuntu-latest)",
            "Source and tests (windows-latest)",
            "Source and tests (macos-latest)",
            "PR desktop JAR integrity",
        ):
            self.assertIn(name, self.source)
        self.assertIn("./gradlew build --no-daemon --console=plain", self.source)

    def test_expected_absent_preview_release_tag_does_not_raise_on_404(self):
        # Regression: gh api GET /releases/tags/<new tag> returns 404 before
        # the first publication and PowerShell -ErrorActionPreference Stop
        # can terminate the job even with stderr redirected to null.
        self.assertIn('gh api "repos/$repo/releases?per_page=100"', self.source)
        self.assertIn("releaseInventory | Where-Object", self.source)
        self.assertNotIn('gh api "repos/$repo/releases/tags/$tag"', self.source)

    def test_source_bound_custom_version_not_stale_upstream_update(self):
        # A complete Custom 2.2 beta must not identify itself as upstream 2.1.1.
        import re
        gradle = pathlib.Path("gradle.properties").read_text(encoding="utf-8")
        self.assertRegex(gradle, r"(?m)^version\s*=\s*\d+\.\d+\.\d+-(?:beta|rc)\.\d+$")
        checker = pathlib.Path("src/main/kotlin/app/morphe/engine/UpdateChecker.kt").read_text(
            encoding="utf-8"
        )
        self.assertIn("api.github.com/repos/lxsdd/morphe-desktop-public/releases", checker)
        self.assertNotIn("MorpheApp/morphe-desktop/refs/heads", checker)
        self.assertIn("RELEASE_VERSION=$releaseVersion", self.source)
        self.assertIn('custom-v$releaseVersion-$short', self.source)
        self.assertNotIn('custom-v2.2-core-preview-$short', self.source)
        self.assertNotIn('The internal app version may still show 2.1.1', self.source)

    def test_patcher_290_real_experimental_source_is_immutable_and_not_an_app_update(self):
        catalog = pathlib.Path("gradle/libs.versions.toml").read_text(encoding="utf-8")
        workflow = pathlib.Path(".github/workflows/build_pull_request.yml").read_text(encoding="utf-8")
        test = pathlib.Path("src/test/kotlin/app/morphe/engine/OfficialStablePatchBundleSmokeTest.kt").read_text(encoding="utf-8")
        self.assertIn('morphe-patcher = "2.9.1-dev.8"', catalog)
        self.assertIn("v2.6.0-dev.13/patches-2.6.0-dev.13.mpp", workflow)
        self.assertIn("ccfff99ef29ddf5f07782a80c0ff8bb11865a43c261d94c9735bf93c0225d6e5", workflow)
        self.assertIn("MORPHE_OFFICIAL_EXPERIMENTAL_PATCHES_TEST_FILE", workflow)
        self.assertNotIn("v2.6.0-dev.7/patches-2.6.0-dev.7.mpp", workflow)
        self.assertIn("experimentalOfficialBundleLoadsWithPatcher291Dev5AndKeepsSigner", test)
        self.assertIn('assertEquals("2.9.1-dev.8", PatcherCompatibility.currentPatcherVersion)', test)

    def test_upstream23_source_progress_is_really_wired_without_weaker_custom_guards(self):
        loader = pathlib.Path("src/main/kotlin/app/morphe/gui/util/EnabledSourcesLoader.kt").read_text(encoding="utf-8")
        vm = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/home/HomeViewModel.kt").read_text(encoding="utf-8")
        banner = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/home/components/HomeBanners.kt").read_text(encoding="utf-8")
        home = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/home/HomeScreen.kt").read_text(encoding="utf-8")
        state = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/components/SourceUpdateBanner.kt").read_text(encoding="utf-8")
        self.assertIn("onSourceProgress: ((SourceLoadProgress) -> Unit)?", loader)
        self.assertIn("val done = completed.incrementAndGet()", loader)
        self.assertIn("val usableResolvedSources: List<ResolvedSource>", loader)
        self.assertIn("sourceReloadEpoch.incrementAndGet()", vm)
        self.assertIn("if (sourceReloadEpoch.get() != sourceEpoch) state", vm)
        self.assertIn("onSourceProgress = { event ->", vm)
        self.assertIn("sourceUpdateBanner = _uiState.value.sourceUpdateBanner.finished(", vm)
        self.assertIn("usableSources = usableResolved.size", vm)
        self.assertIn("failedSources = failedSourceIds.size", vm)
        self.assertIn("onlyLegacyPatcherFailures(", vm)
        self.assertIn("SourceUpdateBanner(", banner)
        self.assertIn("onDismissSourceUpdate = { viewModel.dismissSourceUpdateBanner() }", home)
        self.assertIn("usableSources == total && failedSources == 0", state)
        self.assertIn("MorpheBannerDismiss(onClick = onDismiss)", state)
        self.assertNotIn("PatchEngine.patch(", state)

    def test_desktop23_source_version_browser_is_wired_to_custom_safe_actions(self):
        model = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/patches/VersionBrowserModel.kt").read_text(encoding="utf-8")
        vm = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/patches/PatchesViewModel.kt").read_text(encoding="utf-8")
        ui = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/patches/PatchesScreen.kt").read_text(encoding="utf-8")
        browser = pathlib.Path("src/main/kotlin/app/morphe/gui/ui/screens/patches/components/patches/CustomSourceVersionBrowser.kt").read_text(encoding="utf-8")
        tests = pathlib.Path("src/test/kotlin/app/morphe/gui/ui/screens/patches/VersionBrowserModelTest.kt").read_text(encoding="utf-8")
        self.assertIn("internal fun visibleSourceReleases(", model)
        self.assertIn("state.stableReleases + state.devReleases", model)
        self.assertIn("state.isOffline", model)
        self.assertIn("FollowMode.PINNED -> preference.pinnedTag", model)
        self.assertIn("sourceReleaseIsInUse", model)
        self.assertIn("val releaseLoadEpoch = AtomicLong(0)", vm)
        self.assertIn("if (releaseLoadEpoch.get() != loadEpoch) return@launch", vm)
        self.assertIn("sourceId = activeSourceId", vm)
        self.assertIn("inUseTag = sourceInUseTag(", vm)
        self.assertIn("configRepository.setSourceVersionPref(activeSourceId, pref)", vm)
        self.assertIn("patchSourceManager.updateSource(", vm)
        # Cached patch presence alone is not evidence that the source's
        # previously pinned signing key still verifies those bytes.
        # The versions browser must retain cache selection but only through
        # the source-scoped, cryptographically verified lookup.
        self.assertIn("patchRepository.getVerifiedCachedFile", vm)
        self.assertNotIn("PatchCache.getCachedFile(", vm)
        self.assertIn("refreshSelectedCachedFile(release)", vm)
        self.assertIn("withContext(Dispatchers.IO)", vm)
        self.assertIn("CustomVersionRail(", ui)
        self.assertIn("CustomVersionDetail(", ui)
        self.assertEqual(1, ui.count("BottomActionBar("))
        self.assertNotIn("ChannelSelector(", ui)
        self.assertIn("viewModel::setVersionQuery", ui)
        self.assertIn("viewModel::selectRelease", ui)
        self.assertIn("viewModel.confirmSelection", ui)
        self.assertIn("viewModel.downloadPatches", ui)
        self.assertIn("viewModel.exportOptionsJson", ui)
        self.assertIn("OutlinedTextField(", browser)
        self.assertIn("onPreviewKeyEvent", browser)
        self.assertIn("stringResource(Res.string.custom_versions_offline_warning)", browser)
        self.assertIn("sourceReleaseIsInUse(state, release)", browser)
        self.assertIn("experimentalReleasesAreSearchableFromTheStableTab", tests)
        self.assertIn("missingPinnedReleaseIsNotSilentlyReplaced", tests)

    def test_beta13_zip_checksum_readback_precedes_exact_retirement(self):
        self.assertIn("gh release create", self.source)
        self.assertIn("--prerelease", self.source)
        self.assertIn("gh release download", self.source)
        self.assertIn("Beta.14 keeps previously published beta.13", self.source)
        # Exact consumed beta.13-only retirement cannot trigger for beta.14.
        self.assertIn("if ($env:RELEASE_VERSION -eq '2.2.0-beta.13')", self.source)
        self.assertNotIn("if ($env:RELEASE_VERSION -eq '2.2.0-beta.14')", self.source)
        self.assertIn("Published ZIP bytes do not match", self.source)
        self.assertIn("Published checksum manifest mismatch", self.source)
        self.assertIn("if ($env:RELEASE_VERSION -eq '2.2.0-beta.13')", self.source)
        self.assertNotIn("if ($env:RELEASE_VERSION -eq '2.2.0-beta.10')", self.source)
        self.assertIn("gh release delete $item.Tag --repo $repo --cleanup-tag --yes", self.source)
        self.assertEqual(1, self.source.count("gh release delete $item.Tag"))
        self.assertLess(self.source.index('Published checksum manifest mismatch'),
                        self.source.index('gh release delete $item.Tag'))
        self.assertLess(self.source.index('PUBLIC_PREVIEW=PASS'),
                        self.source.index('gh release delete $item.Tag'))
        self.assertIn("PUBLIC_OLDER_RELEASE_RETIREMENT=PASS", self.source)
        self.assertNotIn("git push", self.source)
        self.assertNotIn("gh pr merge", self.source)

    def test_beta13_retirement_targets_exactly_beta10_and_beta11_and_fails_closed(self):
        items = (
            ("custom-v2.2.0-beta.10-31eabb5f0495", "456113435",
             "31eabb5f04952c6f8e1bc9da3152160b3e58a68b",
             "sha256:b37b5b8803abaf87500c73e8a1c42556d84a7a3dfd709275089238aa74584439"),
            ("custom-v2.2.0-beta.11-545484074059", "463639468",
             "545484074059d0d20eebf5240befdc53ef73e1c4",
             "sha256:cc4e55e44b07c3e944105be176cb4eb15f6f025df2b99af74165355be128b474"),
        )
        for tag, release_id, source, digest in items:
            self.assertIn("Tag = '" + tag + "'", self.source)
            self.assertIn("Id = " + release_id, self.source)
            self.assertIn("Source = '" + source + "'", self.source)
            self.assertIn("Digest = '" + digest + "'", self.source)
        self.assertEqual(2, self.source.count("@{ Tag = 'custom-v2.2.0-beta."))
        self.assertNotIn("custom-v2.2.0-beta.9-1be9ee4280bc", self.source)
        self.assertIn("if ($live.Count -ne 3)", self.source)
        self.assertIn("if ($after.Count -ne 1", self.source)
        self.assertIn("Unexpected total public release inventory", self.source)
        self.assertIn("Beta.13 owner label or PR SHA changed before retirement", self.source)
        self.assertIn("Verified beta.13 release missing or its exact source changed", self.source)
        self.assertIn("Newly published beta.13 asset digest differs", self.source)
        self.assertIn("Unexpected older full-beta release count", self.source)
        self.assertIn("-[0-9a-f]{12}$' -and", self.source)
        self.assertIn("$record[0].target_commitish -ne $item.Source", self.source)
        self.assertIn("digest differs; refuse retirement", self.source)
        self.assertIn("Latest verified beta.13 release not preserved", self.source)
        self.assertIn("github.actor == github.repository_owner", self.source)
        self.assertIn("gh release delete $item.Tag --repo $repo --cleanup-tag --yes", self.source)

    def test_release_workflow_yaml_literal_does_not_escape_script_indentation(self):
        # A dedented line in a PowerShell run: | block invalidates the entire
        # GitHub Actions workflow even when Python and Kotlin checks are green.
        tail = self.source.split(
            "      - name: Create complete Windows ZIP and publish only when owner approval persists",
            1
        )[1].split("        run: |", 1)[1]
        for offset, line in enumerate(tail.splitlines(), start=1):
            if line.strip():
                self.assertTrue(
                    line.startswith("          "),
                    f"YAML script escaped run literal at line {offset}",
                )
        self.assertIn("PUBLIC_OLDER_RELEASE_RETIREMENT=PASS COUNT=2", tail)
        self.assertNotIn("\\n -and\\n", tail)

    def test_beta15_retirement_is_only_exact_beta13_and_beta14_after_verified_download(self):
        # The owner authorized beta.15 to supersede exactly the two
        # remaining publicly published full betas.
        self.assertIn("github.actor == github.repository_owner", self.source)
        self.assertIn("if ($env:RELEASE_VERSION -eq '2.2.0-beta.15')", self.source)
        self.assertEqual(1, self.source.count("gh release delete $oldItem.OldTag"))
        self.assertEqual(2, self.source.count("@{ OldTag = 'custom-v2.2.0-beta."))
        for tag, release_id, sha, zip_digest, sum_digest in (
            (
                "custom-v2.2.0-beta.13-8a909f59d394",
                "463966661", "8a909f59d3947f51e3682357bd0afb6469ef94c4",
                "sha256:8be44d606c0af812925a4b636c986db8908a205052b9d96213631844fbf574d3",
                "sha256:5148634619a35da36d6ce39113450bbe0c097fe7ae9c0ef9ff882c836548d733",
            ),
            (
                "custom-v2.2.0-beta.14-d334bede2488",
                "464721260", "d334bede24881155a01f08271d416deffce4a5ef",
                "sha256:ce5157a6c002e7e3b48a5dae0ebcfb03c5d0db7d8c1ea940e58c708379034d37",
                "sha256:785bc94ee8479d6f741ef5e27d06c0709193b10bd92e20cfa9257eee94ad7eb1",
            ),
        ):
            for marker in (tag, "OldId = " + release_id, sha, zip_digest, sum_digest):
                self.assertIn(marker, self.source)
        self.assertIn("if ($live.Count -ne 3)", self.source)
        self.assertIn("$oldFull.Count -ne $olderExact.Count", self.source)
        self.assertIn("$ownerPr.head.sha -ne $env:EXACT_SHA", self.source)
        self.assertIn("$newRelease[0].target_commitish -ne $env:EXACT_SHA", self.source)
        self.assertIn('$newZip[0].digest -ne "sha256:$actual"', self.source)
        self.assertIn("$found[0].assets.Count -ne 2", self.source)
        self.assertIn("$after.Count -ne 1", self.source)
        self.assertIn("PUBLIC_OLDER_RELEASE_RETIREMENT=PASS COUNT=2", self.source)
        self.assertLess(self.source.index('Published checksum manifest mismatch'),
                        self.source.index("gh release delete $oldItem.OldTag"))
        self.assertLess(self.source.index('PUBLIC_PREVIEW=PASS'),
                        self.source.index("gh release delete $oldItem.OldTag"))
        self.assertNotIn("gh release delete --all", self.source)

    def test_beta15_retirement_cannot_activate_in_earlier_or_later_release(self):
        # One-time exact-version cleanup, not a future automatic garbage collector.
        self.assertEqual(2, self.source.count("if ($env:RELEASE_VERSION -eq '2.2.0-beta.15')"))
        self.assertIn("if ($env:RELEASE_VERSION -eq '2.2.0-beta.13')", self.source)
        self.assertNotIn("gh release delete $env:RELEASE_TAG", self.source)
        self.assertNotIn("git push", self.source)
        self.assertNotIn("gh pr merge", self.source)

    def test_public_ci_real_mpp_fixtures_remain_sha_pinned_and_do_not_bypass_removed_sources(self):
        # A retired 404 repository and a GitHub ToS-blocked repository cannot
        # be CI prerequisites; no unverified mirror or best-effort skip.
        workflow = pathlib.Path(".github/workflows/build_pull_request.yml").read_text(encoding="utf-8")
        self.assertNotIn("github.com/riky-dev/morphe-patches/releases/download/", workflow)
        self.assertNotIn("github.com/hoo-dles/morphe-patches/releases/download/", workflow)
        self.assertIn("sha256sum -c -", workflow)
        for approved in (
            "MORPHE_OFFICIAL_PATCHES_TEST_FILE",
            "MORPHE_THIRDPARTY_PATCHES_TEST_FILE",
            "MORPHE_OFFICIAL_LATEST_PATCHES_TEST_FILE",
            "MORPHE_PIKO_PATCHES_TEST_FILE",
            "MORPHE_FROGGO_PATCHES_TEST_FILE",
            "MORPHE_PATCHEDUP_PATCHES_TEST_FILE",
            "MORPHE_ALIEXPRESS_PATCHES_TEST_FILE",
        ):
            self.assertIn(approved, workflow)



    def test_official_mpp_cache_never_replaces_digest_gate(self):
        workflow = pathlib.Path(".github/workflows/build_pull_request.yml").read_text(encoding="utf-8")
        restore = workflow.split("- name: Restore exact official MPP fixture cache", 1)[1].split("- name: Verify pinned official MPP runtime fixtures", 1)[0]
        verify = workflow.split("- name: Verify pinned official MPP runtime fixtures", 1)[1].split("- name: Save verified official MPP fixture cache", 1)[0]
        save = workflow.split("- name: Save verified official MPP fixture cache", 1)[1].split("- name: Verify pinned community and legacy MPP runtime fixtures", 1)[0]
        self.assertIn("actions/cache/restore@55cc8345863c7cc4c66a329aec7e433d2d1c52a9", restore)
        self.assertIn("actions/cache/save@55cc8345863c7cc4c66a329aec7e433d2d1c52a9", save)
        self.assertNotIn("restore-keys:", restore)
        self.assertEqual(restore.split("key: ", 1)[1].strip(), save.split("key: ", 1)[1].strip())
        self.assertIn("github.event.pull_request.head.repo.full_name == github.repository", restore)
        self.assertIn("github.event.pull_request.head.repo.full_name == github.repository", save)
        for name, digest in (
            ("official", "114eafa139ea3018f35af3498e8e67fe7850d4dd22a6065a02e891699dcc5e96"),
            ("official23", "e9add83341dca919f32dc565a52aadbec3abd55cea47745bdc0f7e84a49a0412"),
            ("experimental", "ccfff99ef29ddf5f07782a80c0ff8bb11865a43c261d94c9735bf93c0225d6e5"),
        ):
            self.assertIn('test ! -L "
        self.assertIn("python tools/require_monotonic_public_beta.py", self.source)
        self.assertIn("Public prerelease version is not strictly newer", self.source)
        self.assertIn("PUBLIC_RELEASE_VERSION=PASS", pathlib.Path(
            "tools/require_monotonic_public_beta.py"
        ).read_text(encoding="utf-8"))
        self.assertIn("CURRENT_PATCHER_VERSION=2.9.1-dev.8", self.source)
        self.assertNotIn("OFFICIAL_PATCHER_BASE=v2.4.0", self.source)

    def test_monotonic_release_guard_rejects_same_older_and_malformed(self):
        from require_monotonic_public_beta import require_newer_public_beta
        latest = [{"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False}]
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.6", latest)
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.5", latest)
        with self.assertRaisesRegex(ValueError, "Invalid full Custom version"):
            require_newer_public_beta("2.2.0", latest)
        with self.assertRaisesRegex(ValueError, "Ambiguous full Custom release tag"):
            require_newer_public_beta("2.2.0-beta.7", [
                {"tag_name": "custom-v2.2.0-beta.6-bad", "draft": False}
            ])
        with self.assertRaisesRegex(ValueError, "paginated"):
            require_newer_public_beta("2.2.0-beta.7", latest * 100)

    def test_monotonic_release_guard_accepts_new_beta_and_future_release_order(self):
        from require_monotonic_public_beta import require_newer_public_beta
        prior = [
            {"tag_name": "custom-v2.2.0-beta.6-81fff4b45b94", "draft": False},
            {"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False},
            {"tag_name": "custom-v2.2-core-preview-970ddcf0b271", "draft": False},
            {"tag_name": "custom-v2.2.0-rc.9-123456789abc", "draft": True},
        ]
        self.assertTrue(require_newer_public_beta("2.2.0-beta.7", prior))
        self.assertTrue(require_newer_public_beta("2.2.0-rc.1", prior))
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.99", [
                {"tag_name": "custom-v2.2.0-rc.1-123456789abc", "draft": False}
            ])
        self.assertTrue(require_newer_public_beta("2.2.1-beta.1", [
            {"tag_name": "custom-v2.2.0-rc.99-123456789abc", "draft": False}
        ]))


    def test_explicit_empty_keystore_entry_password_matches_upstream_250(self):
        # A supplied empty entry password is NOT the same as an omitted default.
        config = pathlib.Path(
            "src/main/kotlin/app/morphe/engine/config/EngineConfig.kt"
        ).read_text(encoding="utf-8")
        signing = pathlib.Path(
            "src/main/kotlin/app/morphe/gui/ui/components/settings/SigningSection.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("password = keystoreEntryPassword,", config)
        self.assertNotIn("password = keystoreEntryPassword.ifEmpty", config)
        inspect = signing.split("KeystoreService.shared.inspectKeystore(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", inspect)
        self.assertNotIn("localEntryPassword.ifEmpty", inspect)
        exporting = signing.split("val details = ApkUtils.KeyStoreDetails(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", exporting)
        self.assertNotIn("localEntryPassword.ifEmpty", exporting)
        # Existing default credentials for newly generated keystores are unchanged.
        self.assertIn(
            "entryPassword = localEntryPassword.ifEmpty { DEFAULT_KEYSTORE_PASSWORD }",
            signing,
        )

if __name__ == "__main__":
    unittest.main()
 + name + '"', verify)
            self.assertIn('if [[ ! -f "
        self.assertIn("python tools/require_monotonic_public_beta.py", self.source)
        self.assertIn("Public prerelease version is not strictly newer", self.source)
        self.assertIn("PUBLIC_RELEASE_VERSION=PASS", pathlib.Path(
            "tools/require_monotonic_public_beta.py"
        ).read_text(encoding="utf-8"))
        self.assertIn("CURRENT_PATCHER_VERSION=2.9.1-dev.8", self.source)
        self.assertNotIn("OFFICIAL_PATCHER_BASE=v2.4.0", self.source)

    def test_monotonic_release_guard_rejects_same_older_and_malformed(self):
        from require_monotonic_public_beta import require_newer_public_beta
        latest = [{"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False}]
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.6", latest)
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.5", latest)
        with self.assertRaisesRegex(ValueError, "Invalid full Custom version"):
            require_newer_public_beta("2.2.0", latest)
        with self.assertRaisesRegex(ValueError, "Ambiguous full Custom release tag"):
            require_newer_public_beta("2.2.0-beta.7", [
                {"tag_name": "custom-v2.2.0-beta.6-bad", "draft": False}
            ])
        with self.assertRaisesRegex(ValueError, "paginated"):
            require_newer_public_beta("2.2.0-beta.7", latest * 100)

    def test_monotonic_release_guard_accepts_new_beta_and_future_release_order(self):
        from require_monotonic_public_beta import require_newer_public_beta
        prior = [
            {"tag_name": "custom-v2.2.0-beta.6-81fff4b45b94", "draft": False},
            {"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False},
            {"tag_name": "custom-v2.2-core-preview-970ddcf0b271", "draft": False},
            {"tag_name": "custom-v2.2.0-rc.9-123456789abc", "draft": True},
        ]
        self.assertTrue(require_newer_public_beta("2.2.0-beta.7", prior))
        self.assertTrue(require_newer_public_beta("2.2.0-rc.1", prior))
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.99", [
                {"tag_name": "custom-v2.2.0-rc.1-123456789abc", "draft": False}
            ])
        self.assertTrue(require_newer_public_beta("2.2.1-beta.1", [
            {"tag_name": "custom-v2.2.0-rc.99-123456789abc", "draft": False}
        ]))


    def test_explicit_empty_keystore_entry_password_matches_upstream_250(self):
        # A supplied empty entry password is NOT the same as an omitted default.
        config = pathlib.Path(
            "src/main/kotlin/app/morphe/engine/config/EngineConfig.kt"
        ).read_text(encoding="utf-8")
        signing = pathlib.Path(
            "src/main/kotlin/app/morphe/gui/ui/components/settings/SigningSection.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("password = keystoreEntryPassword,", config)
        self.assertNotIn("password = keystoreEntryPassword.ifEmpty", config)
        inspect = signing.split("KeystoreService.shared.inspectKeystore(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", inspect)
        self.assertNotIn("localEntryPassword.ifEmpty", inspect)
        exporting = signing.split("val details = ApkUtils.KeyStoreDetails(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", exporting)
        self.assertNotIn("localEntryPassword.ifEmpty", exporting)
        # Existing default credentials for newly generated keystores are unchanged.
        self.assertIn(
            "entryPassword = localEntryPassword.ifEmpty { DEFAULT_KEYSTORE_PASSWORD }",
            signing,
        )

if __name__ == "__main__":
    unittest.main()
 + name + '" ]]; then', verify)
            self.assertIn('fi\n          echo "' + digest + '  
        self.assertIn("python tools/require_monotonic_public_beta.py", self.source)
        self.assertIn("Public prerelease version is not strictly newer", self.source)
        self.assertIn("PUBLIC_RELEASE_VERSION=PASS", pathlib.Path(
            "tools/require_monotonic_public_beta.py"
        ).read_text(encoding="utf-8"))
        self.assertIn("CURRENT_PATCHER_VERSION=2.9.1-dev.8", self.source)
        self.assertNotIn("OFFICIAL_PATCHER_BASE=v2.4.0", self.source)

    def test_monotonic_release_guard_rejects_same_older_and_malformed(self):
        from require_monotonic_public_beta import require_newer_public_beta
        latest = [{"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False}]
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.6", latest)
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.5", latest)
        with self.assertRaisesRegex(ValueError, "Invalid full Custom version"):
            require_newer_public_beta("2.2.0", latest)
        with self.assertRaisesRegex(ValueError, "Ambiguous full Custom release tag"):
            require_newer_public_beta("2.2.0-beta.7", [
                {"tag_name": "custom-v2.2.0-beta.6-bad", "draft": False}
            ])
        with self.assertRaisesRegex(ValueError, "paginated"):
            require_newer_public_beta("2.2.0-beta.7", latest * 100)

    def test_monotonic_release_guard_accepts_new_beta_and_future_release_order(self):
        from require_monotonic_public_beta import require_newer_public_beta
        prior = [
            {"tag_name": "custom-v2.2.0-beta.6-81fff4b45b94", "draft": False},
            {"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False},
            {"tag_name": "custom-v2.2-core-preview-970ddcf0b271", "draft": False},
            {"tag_name": "custom-v2.2.0-rc.9-123456789abc", "draft": True},
        ]
        self.assertTrue(require_newer_public_beta("2.2.0-beta.7", prior))
        self.assertTrue(require_newer_public_beta("2.2.0-rc.1", prior))
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.99", [
                {"tag_name": "custom-v2.2.0-rc.1-123456789abc", "draft": False}
            ])
        self.assertTrue(require_newer_public_beta("2.2.1-beta.1", [
            {"tag_name": "custom-v2.2.0-rc.99-123456789abc", "draft": False}
        ]))


    def test_explicit_empty_keystore_entry_password_matches_upstream_250(self):
        # A supplied empty entry password is NOT the same as an omitted default.
        config = pathlib.Path(
            "src/main/kotlin/app/morphe/engine/config/EngineConfig.kt"
        ).read_text(encoding="utf-8")
        signing = pathlib.Path(
            "src/main/kotlin/app/morphe/gui/ui/components/settings/SigningSection.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("password = keystoreEntryPassword,", config)
        self.assertNotIn("password = keystoreEntryPassword.ifEmpty", config)
        inspect = signing.split("KeystoreService.shared.inspectKeystore(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", inspect)
        self.assertNotIn("localEntryPassword.ifEmpty", inspect)
        exporting = signing.split("val details = ApkUtils.KeyStoreDetails(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", exporting)
        self.assertNotIn("localEntryPassword.ifEmpty", exporting)
        # Existing default credentials for newly generated keystores are unchanged.
        self.assertIn(
            "entryPassword = localEntryPassword.ifEmpty { DEFAULT_KEYSTORE_PASSWORD }",
            signing,
        )

if __name__ == "__main__":
    unittest.main()
 + name + '" | sha256sum -c -', verify)
        self.assertEqual(workflow.count("sha256sum -c -"), 8)
        self.assertNotIn("continue-on-error:", restore + verify + save)

    def test_monotonic_release_guard_is_executed_before_publication(self):
        self.assertIn("python tools/require_monotonic_public_beta.py", self.source)
        self.assertIn("Public prerelease version is not strictly newer", self.source)
        self.assertIn("PUBLIC_RELEASE_VERSION=PASS", pathlib.Path(
            "tools/require_monotonic_public_beta.py"
        ).read_text(encoding="utf-8"))
        self.assertIn("CURRENT_PATCHER_VERSION=2.9.1-dev.8", self.source)
        self.assertNotIn("OFFICIAL_PATCHER_BASE=v2.4.0", self.source)

    def test_monotonic_release_guard_rejects_same_older_and_malformed(self):
        from require_monotonic_public_beta import require_newer_public_beta
        latest = [{"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False}]
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.6", latest)
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.5", latest)
        with self.assertRaisesRegex(ValueError, "Invalid full Custom version"):
            require_newer_public_beta("2.2.0", latest)
        with self.assertRaisesRegex(ValueError, "Ambiguous full Custom release tag"):
            require_newer_public_beta("2.2.0-beta.7", [
                {"tag_name": "custom-v2.2.0-beta.6-bad", "draft": False}
            ])
        with self.assertRaisesRegex(ValueError, "paginated"):
            require_newer_public_beta("2.2.0-beta.7", latest * 100)

    def test_monotonic_release_guard_accepts_new_beta_and_future_release_order(self):
        from require_monotonic_public_beta import require_newer_public_beta
        prior = [
            {"tag_name": "custom-v2.2.0-beta.6-81fff4b45b94", "draft": False},
            {"tag_name": "custom-v2.2.0-beta.6-ca06be0b78a0", "draft": False},
            {"tag_name": "custom-v2.2-core-preview-970ddcf0b271", "draft": False},
            {"tag_name": "custom-v2.2.0-rc.9-123456789abc", "draft": True},
        ]
        self.assertTrue(require_newer_public_beta("2.2.0-beta.7", prior))
        self.assertTrue(require_newer_public_beta("2.2.0-rc.1", prior))
        with self.assertRaisesRegex(ValueError, "strictly newer"):
            require_newer_public_beta("2.2.0-beta.99", [
                {"tag_name": "custom-v2.2.0-rc.1-123456789abc", "draft": False}
            ])
        self.assertTrue(require_newer_public_beta("2.2.1-beta.1", [
            {"tag_name": "custom-v2.2.0-rc.99-123456789abc", "draft": False}
        ]))


    def test_explicit_empty_keystore_entry_password_matches_upstream_250(self):
        # A supplied empty entry password is NOT the same as an omitted default.
        config = pathlib.Path(
            "src/main/kotlin/app/morphe/engine/config/EngineConfig.kt"
        ).read_text(encoding="utf-8")
        signing = pathlib.Path(
            "src/main/kotlin/app/morphe/gui/ui/components/settings/SigningSection.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("password = keystoreEntryPassword,", config)
        self.assertNotIn("password = keystoreEntryPassword.ifEmpty", config)
        inspect = signing.split("KeystoreService.shared.inspectKeystore(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", inspect)
        self.assertNotIn("localEntryPassword.ifEmpty", inspect)
        exporting = signing.split("val details = ApkUtils.KeyStoreDetails(", 1)[1].split(")", 1)[0]
        self.assertIn("localEntryPassword", exporting)
        self.assertNotIn("localEntryPassword.ifEmpty", exporting)
        # Existing default credentials for newly generated keystores are unchanged.
        self.assertIn(
            "entryPassword = localEntryPassword.ifEmpty { DEFAULT_KEYSTORE_PASSWORD }",
            signing,
        )

if __name__ == "__main__":
    unittest.main()
