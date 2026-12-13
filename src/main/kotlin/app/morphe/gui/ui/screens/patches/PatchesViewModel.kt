/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.ui.screens.patches

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.morphe.engine.ReleaseChannel
import app.morphe.engine.model.Release
import app.morphe.engine.options.toPatchBundle
import app.morphe.engine.options.writePatchBundles
import app.morphe.engine.patches.PatchBundleLoader
import app.morphe.engine.patches.PatchCache
import app.morphe.engine.patches.PatchRepository
import app.morphe.engine.patches.PullRequestPatchSource
import app.morphe.engine.util.Logger
import app.morphe.engine.util.newerRelease
import app.morphe.gui.data.model.FollowMode
import app.morphe.gui.data.model.SourceVersionPref
import app.morphe.gui.data.repository.ConfigRepository
import app.morphe.gui.data.repository.PatchSourceManager
import app.morphe.morphe_desktop.generated.resources.*
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString

class PatchesViewModel(
    private val apkName: String,
    private val patchRepository: PatchRepository,
    private val configRepository: ConfigRepository,
    private val localPatchFilePath: String? = null,
    private val patchSourceManager: PatchSourceManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(PatchesUiState())
    val uiState: StateFlow<PatchesUiState> = _uiState.asStateFlow()
    private val releaseLoadEpoch = AtomicLong(0)
    private val downloadEpoch = AtomicLong(0)

    init {
        loadReleases()

        // Observe patch source changes and reload.
        patchSourceManager?.let { psm ->
            viewModelScope.launch {
                psm.sourceVersion.drop(1).collect {
                    Logger.info("PatchesVM: Source changed, reloading...")
                    _uiState.value = PatchesUiState()
                    loadReleases()
                }
            }
        }
    }

    fun loadReleases() {
        val loadEpoch = releaseLoadEpoch.incrementAndGet()
        downloadEpoch.incrementAndGet() // A previous source's download must not update this screen.
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isLoading = true, error = null, isDownloading = false, downloadProgress = 0f,
                downloadedPatchFile = null, cachedReleaseVersions = emptySet(),
            )

            // For local sources, use the file directly.
            if (localPatchFilePath != null) {
                val localFile = File(localPatchFilePath)
                if (localFile.exists()) {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        isLocalSource = true,
                        downloadedPatchFile = localFile
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = getString(Res.string.patches_error_local_file_not_found, localFile.name)
                    )
                }
                return@launch
            }

            val result = patchRepository.fetchReleases()
            // An older remote response must never overwrite the current source's versions.
            if (releaseLoadEpoch.get() != loadEpoch) return@launch

            result.fold(
                onSuccess = { releases ->
                    val stableReleases = releases.filter { !it.isDevRelease() }
                    val devReleases = releases.filter { it.isDevRelease() }

                    val activeSource = patchSourceManager?.getActiveSource()
                    val activeSourceId = activeSource?.id
                    val pref = activeSourceId?.let { configRepository.getSourceVersionPrefs()[it] }
                    // Persisted source mode is authoritative even if old channel flags drift.
                    val usePreRelease = when (pref?.mode) {
                        FollowMode.FOLLOW_DEV -> true
                        FollowMode.FOLLOW_STABLE -> false
                        FollowMode.PINNED, null -> activeSource?.usePreRelease == true
                    }

                    val savedVersion = when (pref?.mode) {
                        FollowMode.PINNED -> pref.pinnedTag
                        else -> if (usePreRelease) {
                            newerRelease(devReleases.firstOrNull(), stableReleases.firstOrNull())?.tagName
                        } else {
                            stableReleases.firstOrNull()?.tagName
                        }
                    }

                    // Never preselect a substitute when the configured source pin is missing.
                    val initialRelease = initialSourceRelease(
                        pref, savedVersion, stableReleases + devReleases,
                        if (usePreRelease) newerRelease(devReleases.firstOrNull(), stableReleases.firstOrNull())
                        else stableReleases.firstOrNull(),
                    )

                    val initialChannel = if (initialRelease != null && initialRelease.isDevRelease()) {
                        ReleaseChannel.DEV
                    } else {
                        ReleaseChannel.STABLE
                    }

                    // Signature verification is I/O and must never block the UI thread.
                    // An unverified cached bundle must not appear ready for use.
                    val cachedFile = withContext(Dispatchers.IO) {
                        initialRelease?.let(patchRepository::getVerifiedCachedFile)
                    }

                    val cachedVersions = withContext(Dispatchers.IO) {
                        releases.filter { patchRepository.getVerifiedCachedFile(it) != null }
                            .map { it.tagName }.toSet()
                    }
                    if (releaseLoadEpoch.get() != loadEpoch) return@launch

                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        isOffline = false,
                        offlineReleases = emptyList(),
                        stableReleases = stableReleases,
                        devReleases = devReleases,
                        selectedChannel = initialChannel,
                        selectedRelease = initialRelease,
                        downloadedPatchFile = cachedFile,
                        cachedReleaseVersions = cachedVersions,
                        sourceId = activeSourceId,
                        sourceName = activeSource?.name,
                        sourceTrackingMode = pref?.mode,
                        inUseTag = sourceInUseTag(pref, usePreRelease, stableReleases, devReleases),
                    )
                    Logger.info("Loaded ${stableReleases.size} stable and ${devReleases.size} dev releases, saved=$savedVersion, selected=${initialRelease?.tagName}, cached: ${cachedFile != null}")
                },
                onFailure = { e ->
                    val prNumber = (patchRepository.remoteSource as? PullRequestPatchSource)?.prNumber
                    val offlineReleases = withContext(Dispatchers.IO) {
                        PatchCache.listOfflineReleases(patchRepository.cacheKey, prNumber)
                            .filter { patchRepository.getVerifiedCachedFile(it) != null }
                    }
                    if (releaseLoadEpoch.get() != loadEpoch) return@launch
                    if (offlineReleases.isNotEmpty()) {
                        val activeSource = patchSourceManager?.getActiveSource()
                        val activeSourceId = activeSource?.id
                        val pref = activeSourceId?.let { configRepository.getSourceVersionPrefs()[it] }
                        val usePreRelease = when (pref?.mode) {
                            FollowMode.FOLLOW_DEV -> true
                            FollowMode.FOLLOW_STABLE -> false
                            FollowMode.PINNED, null -> activeSource?.usePreRelease == true
                        }

                        val savedVersion = when (pref?.mode) {
                            FollowMode.PINNED -> pref.pinnedTag
                            else -> if (usePreRelease) {
                                newerRelease(
                                    offlineReleases.firstOrNull { it.isDevRelease() },
                                    offlineReleases.firstOrNull { !it.isDevRelease() },
                                )?.tagName
                            } else {
                                offlineReleases.firstOrNull { !it.isDevRelease() }?.tagName
                            }
                        }

                        // A cached offline release must not silently replace a missing source pin.
                        val offlineFallback = if (usePreRelease) {
                            newerRelease(
                                offlineReleases.firstOrNull { it.isDevRelease() },
                                offlineReleases.firstOrNull { !it.isDevRelease() },
                            ) ?: offlineReleases.firstOrNull()
                        } else {
                            offlineReleases.firstOrNull { !it.isDevRelease() } ?: offlineReleases.firstOrNull()
                        }
                        val selected = initialSourceRelease(
                            pref, savedVersion, offlineReleases, offlineFallback,
                        )

                        val cachedFile = withContext(Dispatchers.IO) {
                            selected?.let(patchRepository::getVerifiedCachedFile)
                        }
                        if (releaseLoadEpoch.get() != loadEpoch) return@launch

                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            isOffline = true,
                            offlineReleases = offlineReleases,
                            selectedRelease = selected,
                            downloadedPatchFile = cachedFile,
                            cachedReleaseVersions = offlineReleases.map { it.tagName }.toSet(),
                            sourceId = activeSourceId,
                            sourceName = activeSource?.name,
                            sourceTrackingMode = pref?.mode,
                            inUseTag = sourceInUseTag(
                                pref, usePreRelease,
                                offlineReleases.filterNot { it.isDevRelease() },
                                offlineReleases.filter { it.isDevRelease() },
                            ),
                            error = null
                        )
                        Logger.info("Offline, found ${offlineReleases.size} cached release(s), selected=${selected?.tagName}")
                    } else {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            isOffline = true,
                            error = e.message ?: getString(Res.string.patches_error_failed_to_load_releases)
                        )
                    }
                    Logger.error("Failed to load releases", e)
                }
            )
        }
    }

    fun setVersionQuery(query: String) {
        _uiState.value = _uiState.value.copy(versionQuery = query)
    }

    fun selectRelease(release: Release) {
        val previous = _uiState.value
        val changed = previous.selectedRelease?.tagName != release.tagName
        if (changed) downloadEpoch.incrementAndGet()
        _uiState.value = previous.copy(
            selectedRelease = release,
            selectedChannel = releaseChannel(release),
            downloadedPatchFile = null,
            isDownloading = if (changed) false else previous.isDownloading,
            downloadProgress = if (changed) 0f else previous.downloadProgress,
        )
        refreshSelectedCachedFile(release)
        Logger.info("Selected release: ${release.tagName}; verifying cached signature asynchronously")
    }

    fun setChannel(channel: ReleaseChannel) {
        val previous = _uiState.value
        val newRelease = when (channel) {
            ReleaseChannel.STABLE -> previous.stableReleases.firstOrNull()
            ReleaseChannel.DEV -> previous.devReleases.firstOrNull()
        }
        val changed = previous.selectedRelease?.tagName != newRelease?.tagName
        if (changed) downloadEpoch.incrementAndGet()
        _uiState.value = previous.copy(
            selectedChannel = channel,
            selectedRelease = newRelease,
            downloadedPatchFile = null,
            isDownloading = if (changed) false else previous.isDownloading,
            downloadProgress = if (changed) 0f else previous.downloadProgress,
        )
        newRelease?.let(::refreshSelectedCachedFile)
    }

    /**
     * Never verify large cached MPPs on the Compose/UI thread. Both the
     * source generation and download generation must still match when the
     * verification result returns; a later selection or download wins.
     */
    private fun refreshSelectedCachedFile(release: Release) {
        val loadGeneration = releaseLoadEpoch.get()
        val downloadGeneration = downloadEpoch.get()
        val sourceId = _uiState.value.sourceId
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                patchRepository.getVerifiedCachedFile(release)
            }
            val current = _uiState.value
            if (releaseLoadEpoch.get() != loadGeneration ||
                downloadEpoch.get() != downloadGeneration ||
                current.sourceId != sourceId ||
                current.selectedRelease?.tagName != release.tagName ||
                current.isDownloading
            ) return@launch
            _uiState.value = current.copy(
                downloadedPatchFile = file,
                cachedReleaseVersions = if (file != null) {
                    current.cachedReleaseVersions + release.tagName
                } else {
                    current.cachedReleaseVersions - release.tagName
                },
            )
        }
    }

    fun downloadPatches() {
        val requestState = _uiState.value
        val release = requestState.selectedRelease ?: return
        if (requestState.isDownloading) return

        // A source ID is part of the download's identity, not just its tag/version.
        val requestedSourceId = requestState.sourceId
        val loadGeneration = releaseLoadEpoch.get()
        val requestGeneration = downloadEpoch.incrementAndGet()
        fun isCurrentRequest(): Boolean = canApplySourceDownload(
            _uiState.value, release, requestedSourceId, requestedSourceId,
            downloadEpoch.get() == requestGeneration && releaseLoadEpoch.get() == loadGeneration,
        )

        viewModelScope.launch {
            // The live source resolver is suspend; only query it inside this coroutine.
            if (!isCurrentRequest() || patchSourceManager?.getActiveSource()?.id != requestedSourceId) {
                return@launch
            }
            _uiState.value = _uiState.value.copy(
                isDownloading = true,
                downloadProgress = 0f,
                error = null,
            )

            val result = patchRepository.downloadPatches(release) { progress ->
                // A late callback must not paint progress over another source/release.
                if (isCurrentRequest()) {
                    _uiState.value = _uiState.value.copy(downloadProgress = progress)
                }
            }
            // Re-read the live source after suspension before adopting/persisting a result.
            if (!isCurrentRequest() || patchSourceManager?.getActiveSource()?.id != requestedSourceId) {
                return@launch
            }
            result.fold(
                onSuccess = { patchFile ->
                    _uiState.value = _uiState.value.copy(
                        isDownloading = false,
                        downloadedPatchFile = patchFile,
                        downloadProgress = 1f,
                        cachedReleaseVersions = _uiState.value.cachedReleaseVersions + release.tagName,
                    )
                    Logger.info("Patches downloaded: ${patchFile.absolutePath}")
                    persistReleasePreference(release, "Saved")
                },
                onFailure = { e ->
                    if (e is CancellationException) throw e
                    _uiState.value = _uiState.value.copy(
                        isDownloading = false,
                        error = e.message ?: getString(Res.string.patches_error_failed_to_download_patches),
                    )
                    Logger.error("Failed to download patches", e)
                },
            )
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    /** Confirms the current release selection and persists the preference. */
    fun confirmSelection(onComplete: () -> Unit = {}) {
        val release = _uiState.value.selectedRelease
        if (release == null) {
            onComplete()
            return
        }
        viewModelScope.launch {
            persistReleasePreference(release, "Confirmed")
            onComplete()
        }
    }

    private suspend fun persistReleasePreference(release: Release, actionDescription: String) {
        val activeSource = patchSourceManager?.getActiveSource() ?: return
        val activeSourceId = activeSource.id
        // Source changes may race with the old screen's pending Select action.
        if (_uiState.value.sourceId != activeSourceId) return
        val pref = versionPrefFor(release)
        configRepository.setSourceVersionPref(activeSourceId, pref)
        // Only this exact source's successfully saved selection becomes its "in use" tag.
        if (_uiState.value.sourceId == activeSourceId) {
            _uiState.value = _uiState.value.copy(
                inUseTag = release.tagName,
                sourceTrackingMode = pref.mode,
            )
        }

        val newestDevTag = _uiState.value.devReleases.firstOrNull()?.tagName
        val isDevSelected = release.isDevRelease() && release.tagName == newestDevTag

        if (activeSource.usePreRelease != isDevSelected) {
            patchSourceManager.updateSource(activeSource.copy(usePreRelease = isDevSelected))
        }

        Logger.info("$actionDescription version pref for source '$activeSourceId': $pref")
    }

    /** Converts a selected release into a [SourceVersionPref] (channel follow or pinned tag). */
    private fun versionPrefFor(release: Release): SourceVersionPref {
        val newestStableTag = _uiState.value.stableReleases.firstOrNull()?.tagName
        val newestDevTag = _uiState.value.devReleases.firstOrNull()?.tagName
        val mode = when {
            release.isDevRelease() && release.tagName == newestDevTag -> FollowMode.FOLLOW_DEV
            !release.isDevRelease() && release.tagName == newestStableTag -> FollowMode.FOLLOW_STABLE
            else -> FollowMode.PINNED
        }
        return SourceVersionPref(mode = mode, pinnedTag = release.tagName.takeIf { mode == FollowMode.PINNED })
    }

    /** Exports patch options from the downloaded bundle to a JSON file. */
    fun exportOptionsJson(outputFile: File) {
        val patchFile = _uiState.value.downloadedPatchFile ?: return

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isExporting = true)
            try {
                withContext(Dispatchers.IO) {
                    val patches = PatchBundleLoader.loadFlat(setOf(patchFile))
                    val bundle = patches.toPatchBundle(sourceFiles = setOf(patchFile))
                    writePatchBundles(outputFile, listOf(bundle))
                }
                Logger.info("Exported ${_uiState.value.downloadedPatchFile?.name} options to ${outputFile.path}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    error = getString(Res.string.patches_error_failed_to_export_options, e.message ?: "")
                )
                Logger.error("Failed to export options JSON", e)
            } finally {
                _uiState.value = _uiState.value.copy(isExporting = false)
            }
        }
    }

    fun getApkName(): String = apkName
}

data class PatchesUiState(
    val isLoading: Boolean = false,
    val isOffline: Boolean = false,
    val isLocalSource: Boolean = false,
    val offlineReleases: List<Release> = emptyList(),
    val stableReleases: List<Release> = emptyList(),
    val devReleases: List<Release> = emptyList(),
    val selectedChannel: ReleaseChannel = ReleaseChannel.STABLE,
    val selectedRelease: Release? = null,
    /** Source-scoped persisted release, not the unsaved selection or a generic app update. */
    val sourceId: String? = null,
    val sourceName: String? = null,
    val sourceTrackingMode: FollowMode? = null,
    val inUseTag: String? = null,
    /** Searching spans stable and experimental releases but never rewrites preferences. */
    val versionQuery: String = "",
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedPatchFile: File? = null,
    val cachedReleaseVersions: Set<String> = emptySet(),
    val isExporting: Boolean = false,
    val error: String? = null
) {
    val currentReleases: List<Release>
        get() = if (isOffline) offlineReleases
                else when (selectedChannel) {
                    ReleaseChannel.STABLE -> stableReleases
                    ReleaseChannel.DEV -> devReleases
                }
}
