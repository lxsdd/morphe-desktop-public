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

    def test_current_source_manifest_cache_is_failure_scoped_and_refreshable(self):
        repository = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchRepository.kt"
        ).read_text(encoding="utf-8")
        for marker in (
            "MANIFEST_FAILURE_TTL_MS = 5 * 60 * 1000L",
            "cachedManifests = ConcurrentHashMap<Boolean, Pair<Long, Release>>()",
            "failedManifests = ConcurrentHashMap<Boolean, Long>()",
            "!forceRefresh &&",
            "failedManifests[prerelease]",
            "remoteSource.fetchLatestFromManifest(prerelease)",
            "fallbackPublishedBundleRelease(list, prerelease)",
            "cachedManifests.clear()",
            "failedManifests.clear()",
        ):
            self.assertIn(marker, repository)
        self.assertIn("auditPublishedReleases()", repository)

    def test_linkage_is_not_falsely_reported_as_new_patcher_requirement(self):
        loader = self.multi
        compatibility = Path(
            "src/main/kotlin/app/morphe/engine/PatcherCompatibility.kt"
        ).read_text(encoding="utf-8")
        presenter = Path(
            "src/main/kotlin/app/morphe/gui/util/PatchLoadErrorMessage.kt"
        ).read_text(encoding="utf-8")
        rules = Path("proguard-rules.pro").read_text(encoding="utf-8")
        self.assertIn("e is LinkageError -> PatchBundleLinkageException(", loader)
        self.assertIn("failedClass = e.failedClass", loader)
        self.assertIn("class PatchBundleLinkageException(", compatibility)
        self.assertIn("source_error_bundle_linkage", presenter)
        self.assertIn("-keep class org.slf4j.** { *; }", rules)
        self.assertNotIn("-keep class org.slf4j.nop.** { *; }", rules)

    def test_custom_source_name_survives_manifest_sync_without_discarding_cache(self):
        names = Path(
            "src/main/kotlin/app/morphe/gui/util/PatchSourceNaming.kt"
        ).read_text(encoding="utf-8")
        manager = Path(
            "src/main/kotlin/app/morphe/gui/data/repository/PatchSourceManager.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("fun keepConfiguredName(", names)
        # The effective persisted endpoint, not the untrusted edit form,
        # determines whether a source's signer/release cache is invalidated.
        self.assertIn("val persisted = _allSources.value.firstOrNull { it.id == updated.id }", manager)
        self.assertIn("previous.type != persisted.type || previous.url != persisted.url", manager)
        update_body = manager.split("suspend fun updateSource(updated: PatchSource)", 1)[1]
        update_body = update_body.split("suspend fun syncSourceNameIfChanged(", 1)[0]
        self.assertLess(update_body.index("configRepository.updatePatchSource(updated)"),
                        update_body.index("refreshEnabledSources()"))
        self.assertLess(update_body.index("refreshEnabledSources()"),
                        update_body.index("val persisted = _allSources.value.firstOrNull"))
        self.assertIn("cachedActiveSource = actualActive", update_body)
        self.assertNotIn("cachedActiveSource = updated", update_body)
        self.assertIn("!PatchSourceNaming.keepConfiguredName(current.name, current.url, current.filePath)", manager)
        body = manager.split("suspend fun syncSourceNameIfChanged(", 1)[1]
        self.assertNotIn("repositories.remove(sourceId)", body)

    def test_gui_cache_clear_preserves_signer_and_refusal_state(self):
        gui_cache = Path(
            "src/main/kotlin/app/morphe/gui/data/repository/PatchRepository.kt"
        ).read_text(encoding="utf-8")
        shared_cache = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchCache.kt"
        ).read_text(encoding="utf-8")
        # A cache-clear button must never recursively delete signing.key or
        # refused-release. This is an actual production call-site contract;
        # real asset-only cleanup is native-tested in PatchCacheTrustPreservationTest.
        body = gui_cache.split("fun clearCache(): Boolean", 1)[1]
        self.assertIn("return PatchCache.clearSource(cacheKey)", body)
        self.assertNotIn("deleteRecursively()", body)
        self.assertIn("CacheManager.clearPatchDownloads", shared_cache)
        self.assertIn("signer trust preserved", shared_cache)

    def test_remote_provider_signer_cache_namespaces_are_isolated(self):
        cache = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchCache.kt"
        ).read_text(encoding="utf-8")
        repo = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchRepository.kt"
        ).read_text(encoding="utf-8")
        resolver = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchResolver.kt"
        ).read_text(encoding="utf-8")
        cli = Path(
            "src/main/kotlin/app/morphe/desktop/command/PatchFileResolver.kt"
        ).read_text(encoding="utf-8")
        self.assertIn('PatchProvider.GITLAB -> "@gitlab@$encoded"', cache)
        self.assertIn('PatchProvider.GITHUB -> repoPath', cache)
        self.assertIn("unresolvedLegacyTrustAt(", cache)
        self.assertIn("remoteSource.provider == PatchProvider.GITHUB", repo)
        self.assertIn("PatchCache.sourceDir(cacheKey)", repo)
        self.assertIn("repo.hasUnresolvedLegacyTrust()", resolver)
        self.assertIn("PatchCache.unresolvedLegacyTrust(parsed.repoPath, cacheKey)", cli)

    def test_legacy_github_cache_collision_is_denied_before_use(self):
        guard = Path(
            "src/main/kotlin/app/morphe/gui/data/repository/PatchSourceDuplicateGuard.kt"
        ).read_text(encoding="utf-8")
        manager = Path(
            "src/main/kotlin/app/morphe/gui/data/repository/PatchSourceManager.kt"
        ).read_text(encoding="utf-8")
        config = Path(
            "src/main/kotlin/app/morphe/gui/data/repository/ConfigRepository.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("fun sharesAmbiguousLegacyGitHubCache(", guard)
        self.assertIn("a.first != b.first && a.second == b.second", guard)
        self.assertIn("sameSource(it, candidate) || sharesAmbiguousLegacyGitHubCache(it, candidate)", guard)
        self.assertIn("PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(it, newSource)", config)
        self.assertIn("PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(it, source)", manager)
        self.assertLess(manager.index("refreshEnabledSources()", manager.index("suspend fun initialize()")),
                        manager.index("cachedActiveRepo = getRepositoryForSource(source)", manager.index("suspend fun initialize()")))
        self.assertIn("return null", manager.split("fun getRepositoryForSource(source:", 1)[1])

    def test_legacy_trust_review_surfaces_real_signer_not_unsigned_artifact(self):
        repository = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchRepository.kt"
        ).read_text(encoding="utf-8")
        resolver = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchResolver.kt"
        ).read_text(encoding="utf-8")
        loader = Path(
            "src/main/kotlin/app/morphe/gui/util/EnabledSourcesLoader.kt"
        ).read_text(encoding="utf-8")
        self.assertIn('File.createTempFile(".morphe-signer-review-", ".pending"', repository)
        self.assertIn("remoteSource.downloadAsset(asset, probe)", repository)
        self.assertIn("PatchBundleSignature.verify(probe)", repository)
        self.assertIn("PatchBundleSignerChangedException(observed)", repository)
        self.assertIn("if (observed.isNullOrBlank())", repository)
        self.assertIn("probe.delete()", repository)
        self.assertIn("Error.LegacyTrustReviewRequired(", resolver)
        self.assertNotIn('signer = null,\n                message = "Existing legacy signer/refusal state', resolver)
        self.assertIn("is PatchResolver.Error.LegacyTrustReviewRequired,", loader)

    def test_offline_fallback_and_cache_ui_require_prior_signer_verification(self):
        repository = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchRepository.kt"
        ).read_text(encoding="utf-8")
        resolver = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchResolver.kt"
        ).read_text(encoding="utf-8")
        loader = Path(
            "src/main/kotlin/app/morphe/gui/util/EnabledSourcesLoader.kt"
        ).read_text(encoding="utf-8")
        versions = Path(
            "src/main/kotlin/app/morphe/gui/ui/screens/patches/PatchesViewModel.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("fun verifyCachedBundleForOffline(file: File): Result<File>", repository)
        self.assertIn("val expected = readSigningKey() ?: officialSigningKey", repository)
        self.assertIn("val actual = PatchBundleSignature.verify(file)", repository)
        self.assertIn("file.canonicalFile.parentFile != cacheDirectory", repository)
        self.assertIn("fun getVerifiedCachedFile(release: Release): File?", repository)
        self.assertIn("repo.verifyCachedBundleForOffline(cachedForTag)", resolver)
        self.assertIn("repo.verifyCachedBundleForOffline(cached)", resolver)
        self.assertIn("Error.OfflineCacheUnverified(", resolver)
        self.assertIn("is PatchResolver.Error.OfflineCacheUnverified ->", loader)
        self.assertIn("err.missingSigningKey", loader)
        self.assertIn("Res.string.source_error_cache_no_signing_key", loader)
        self.assertIn("?: throw MissingCachedSignerException(repoPath)", repository)
        self.assertIn("if (verification.exceptionOrNull() !is MissingCachedSignerException)", repository)
        self.assertEqual(resolver.count("missingSigningKey = verification.exceptionOrNull() is PatchRepository.MissingCachedSignerException"), 2)
        self.assertNotIn("PatchCache.getCachedFile(", versions)
        self.assertIn("patchRepository.getVerifiedCachedFile(it) != null", versions)
        self.assertIn("private fun refreshSelectedCachedFile(release: Release)", versions)
        self.assertIn("withContext(Dispatchers.IO)", versions)
        self.assertIn("downloadEpoch.get() != downloadGeneration", versions)
        self.assertIn("cachedReleaseVersions = emptySet()", versions)
        self.assertGreaterEqual(
            versions.count("if (releaseLoadEpoch.get() != loadEpoch) return@launch"), 4
        )

    def test_source_access_errors_and_complete_error_text(self):
        resolver = Path("src/main/kotlin/app/morphe/engine/patches/PatchResolver.kt").read_text(encoding="utf-8")
        loader = Path("src/main/kotlin/app/morphe/gui/util/EnabledSourcesLoader.kt").read_text(encoding="utf-8")
        sheet = Path("src/main/kotlin/app/morphe/gui/ui/components/SourceManagementSheet.kt").read_text(encoding="utf-8")
        self.assertIn("(cause as? HttpService.HttpException)?.status?.value?.takeIf { it == 403 || it == 404 }", resolver)
        self.assertEqual(resolver.count("sourceHttpStatus = sourceAccessStatus(cause),"), 3)
        self.assertIn("Error.ReleaseFetchFailed(message, sourceAccessStatus(cause))", resolver)
        self.assertNotIn("sourceHttpStatus(cause)", resolver)
        for key in ("repository_forbidden", "repository_not_found", "repository_forbidden_cache", "repository_not_found_cache"):
            self.assertIn("Res.string.source_error_" + key, loader)
            for locale in ("values", "values-de-rDE"):
                strings = Path("src/main/composeResources", locale, "strings.xml").read_text(encoding="utf-8")
                self.assertIn('name="source_error_' + key + '"', strings)
        error_text = sheet.split("text = error,", 1)[1].split(")", 2)[0]
        self.assertNotIn("maxLines", error_text)
        self.assertNotIn("TextOverflow.Ellipsis", error_text)
        self.assertIn("Modifier.fillMaxWidth()", sheet.split("text = error,", 1)[1].split("softWrap = true,", 1)[0])

    def test_remote_provider_cancellation_is_not_reported_as_fetch_failure(self):
        for provider in ("GitHubPatchSource.kt", "GitLabPatchSource.kt", "PullRequestPatchSource.kt"):
            content = Path("src/main/kotlin/app/morphe/engine/patches", provider).read_text(encoding="utf-8")
            self.assertIn("import kotlinx.coroutines.CancellationException", content)
            for block in content.split("        } catch (e: Exception) {")[:-1]:
                self.assertTrue(block.endswith("        } catch (e: CancellationException) {\n            throw e\n"), provider)

    def test_patcher_270_is_a_qualified_arsclib_and_real_merge_api_pair(self):
        # The previous 2.5 version freeze cannot remain after an intentional
        # and CI-validated 2.7 API migration. Fail closed on partial upgrades.
        self.assertIn('morphe-patcher = "2.9.1-dev.8"', self.versions)
        self.assertIn('arsclib = "e016e76dcc"', self.versions)
        self.assertNotIn('morphe-patcher = "2.5.0"', self.versions)
        self.assertIn("merger.mergeBundle(", self.patch_engine)
        self.assertNotIn("useBytecodeMode", self.patch_engine)
        self.assertIn("SplitBundleArchiveGuard.validate(inputApk)", self.patch_engine)


    def test_remote_patch_cache_paths_and_cached_signers_fail_closed(self):
        cache = Path("src/main/kotlin/app/morphe/engine/patches/PatchCache.kt").read_text(encoding="utf-8")
        repo = Path("src/main/kotlin/app/morphe/engine/patches/PatchRepository.kt").read_text(encoding="utf-8")
        for marker in (
            "fun cachedFileName(release: Release, asset: ReleaseAsset): String",
            "requirePortableCacheComponent(release.tagName",
            "requirePortableCacheComponent(asset.name",
            "containedCacheFile(sourceDir(repoPath), name)",
            "!java.nio.file.Files.isSymbolicLink(candidate.toPath())",
            "candidate.canonicalFile.parentFile == parent",
        ):
            self.assertIn(marker, cache)
        self.assertIn("val targetFile = runCatching { PatchCache.cachedFile(cacheKey, release, asset) }", repo)
        self.assertIn("checkedTarget.canonicalFile != targetFile.canonicalFile", repo)
        cache_hit = repo.split("PatchCache.getCachedFile(cacheKey, release)?.let { cachedFile ->", 1)[1]
        cache_hit = cache_hit.split("// Stream into an isolated, non-MPP staging file;", 1)[0]
        self.assertIn("verifyCachedBundleForOffline(cachedFile)", cache_hit)
        self.assertNotIn("requireTrustedSigner(", cache_hit)
        self.assertNotIn("PatchBundleSignerChangedException(", cache_hit)
        self.assertNotIn("cachedFile.delete()", cache_hit)


    def test_refused_signer_is_not_trusted_from_marker_and_bundle_is_published_after_verification(self):
        repository = Path(
            "src/main/kotlin/app/morphe/engine/patches/PatchRepository.kt"
        ).read_text(encoding="utf-8")
        for marker in (
            "private suspend fun inspectFreshSignerForReview(",
            "return@withContext inspectFreshSignerForReview(asset, onProgress)",
            'File.createTempFile(".morphe-bundle-", ".pending"',
            "remoteSource.downloadAsset(asset, pending)",
            "verifyFreshSigner(pending, release.publicKey)",
            "java.nio.file.Files.move(",
            "StandardCopyOption.ATOMIC_MOVE",
            "StandardCopyOption.REPLACE_EXISTING",
            "Patch signer trust changed during download",
            "if (!pending.delete() && pending.exists())",
        ):
            self.assertIn(marker, repository)
        self.assertNotIn("remoteSource.downloadAsset(asset, targetFile)", repository)
        refused_block = repository.split("if (refused?.firstOrNull() == releaseMarker) {", 1)[1]
        refused_block = refused_block.split("PatchCache.getCachedFile(cacheKey, release)", 1)[0]
        self.assertIn("inspectFreshSignerForReview(asset, onProgress)", refused_block)
        self.assertNotIn("PatchBundleSignerChangedException(refusedSigner)", refused_block)
        self.assertNotIn("refused.getOrNull(1)", refused_block)


    def test_incompatible_bundle_restores_only_universal_saved_picks(self):
        source = Path("src/main/kotlin/app/morphe/gui/ui/screens/patches/PatchSelectionViewModel.kt").read_text(encoding="utf-8")
        branch = source.split("if (bundleIncompatible) {", 1)[1].split("} else {", 1)[0]
        self.assertIn("combined.intersect(", branch)
        self.assertIn("patches.filter { it.isUniversal }", branch)
        self.assertIn("savedByBundle[bundle.bundleId]?.intersect(universalIds)", source)
        self.assertIn("?: defaultsByBundle[bundle.bundleId].orEmpty()", source)

if __name__ == "__main__":
    unittest.main()
