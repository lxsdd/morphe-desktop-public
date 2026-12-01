/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.morphe.engine.MorpheConstants
import app.morphe.engine.MultiSourceLoader
import app.morphe.engine.PatchEngine
import app.morphe.engine.PatchedAppStore
import app.morphe.engine.DevicePatchDeploymentStore
import app.morphe.engine.AppUpdateCheck
import app.morphe.engine.UpdateInfo
import app.morphe.gui.ui.components.SourceUpdateBannerState
import app.morphe.gui.ui.components.SourceUpdateStatus
import app.morphe.engine.apk.ApkInspector
import app.morphe.engine.apk.ApkOutputNaming
import app.morphe.engine.apk.BundleFormats
import app.morphe.engine.config.EngineConfigRepository
import app.morphe.engine.OriginalApkStore
import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.installation.AdbApkInstaller
import app.morphe.engine.installation.AdbInstallRequest
import app.morphe.gui.util.DeviceInstallConfirmationGate
import app.morphe.gui.util.DeviceInstallConfirmationRequest
import app.morphe.gui.util.PatchedApkRelinker
import app.morphe.gui.util.PatchedApkRelinkResult
import app.morphe.engine.patches.PatchCache
import app.morphe.engine.patches.PatchRepository
import app.morphe.engine.patches.PatchResolver
import app.morphe.engine.readableMessage
import app.morphe.engine.util.AdbException
import app.morphe.engine.util.AdbManager
import app.morphe.engine.util.KeystoreService
import app.morphe.engine.util.FileChecksum
import app.morphe.gui.util.ReadOnlyDeviceBuildVerifier
import app.morphe.gui.util.canCheckRecordedDeviceApk
import app.morphe.engine.util.isNewerVersion
import app.morphe.engine.model.PatchMetadata
import app.morphe.engine.model.forBuildIn
import app.morphe.engine.model.SupportedApp
import app.morphe.engine.model.VersionResolution
import app.morphe.engine.model.VersionStatus
import app.morphe.engine.patches.SupportedAppCatalog
import app.morphe.engine.patches.resolveVersionStatus
import app.morphe.engine.util.PatchSourceHeaders
import app.morphe.engine.util.Logger
import app.morphe.gui.data.model.FollowMode
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.SourceVersionPref
import app.morphe.gui.data.repository.ChangelogRepository
import app.morphe.gui.data.repository.ConfigRepository
import app.morphe.gui.data.repository.PatchSourceManager
import app.morphe.gui.data.repository.UpdateCheckRepository
import app.morphe.gui.ui.screens.home.components.AppListFilter
import app.morphe.gui.ui.screens.home.components.HomeAppSortMode
import app.morphe.gui.ui.screens.home.components.projectHistoryInfoByInstalledPackage
import app.morphe.gui.util.ChangelogParser
import app.morphe.gui.util.ChangelogEntry
import app.morphe.gui.util.UpdateMetadataGenerationGuard
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.util.ChecksumStatus
import app.morphe.gui.util.DeviceMonitor
import app.morphe.gui.util.DeviceAppDiscoveryService
import app.morphe.gui.util.DeviceAppDiscoverySnapshot
import app.morphe.gui.util.AppLabelResolutionState
import app.morphe.gui.util.AppLabelIndexState
import app.morphe.gui.util.DevicePackageMutations
import app.morphe.gui.util.shouldApplyDeviceResult
import app.morphe.gui.util.captureOperationTarget
import app.morphe.gui.util.AppUpdateClassification
import app.morphe.gui.util.SupportedTargetChannel
import app.morphe.gui.util.selectSupportedAppTarget
import app.morphe.gui.util.UpdateMetadataResolution
import app.morphe.gui.util.classifyAppUpdate
import app.morphe.gui.util.EnabledSourcesLoader
import app.morphe.gui.util.PatchSourceNaming
import app.morphe.gui.util.logIfFailed
import app.morphe.gui.util.PatchException
import app.morphe.gui.util.getUserMessage
import app.morphe.gui.util.humanizePatchLoadError
import app.morphe.gui.util.onlyLegacyPatcherFailures
import app.morphe.gui.util.patchSourceHeaders
import app.morphe.morphe_desktop.generated.resources.*
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

class HomeViewModel(
    private val patchSourceManager: PatchSourceManager,
    private val configRepository: ConfigRepository,
    private val updateCheckRepository: UpdateCheckRepository,
    private val patchedAppStore: PatchedAppStore,
    private val changelogRepository: ChangelogRepository,
    private val adbManager: AdbManager = AdbManager(),
    private val engineConfigRepository: EngineConfigRepository = EngineConfigRepository.shared,
    private val keystoreService: KeystoreService = KeystoreService.shared,
) : ViewModel() {

    private var patchRepository: PatchRepository = patchSourceManager.getActiveRepositorySync()
    private var localPatchFilePath: String? = patchSourceManager.getLocalFilePath()
    private var isDefaultSource: Boolean = patchSourceManager.isDefaultSource()

    private val _uiState = MutableStateFlow(HomeUiState(isDefaultSource = isDefaultSource))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    // Cached patches and supported apps
    private var cachedPatches: List<PatchMetadata> = emptyList()
    private var cachedPatchesFile: File? = null
    /** Only successfully loaded patch files across enabled sources. */
    private var cachedAllPatchFiles: List<File> = emptyList()
    private var loadJob: Job? = null
    /** New source reloads invalidate all queued progress from superseded sessions. */
    private val sourceReloadEpoch = AtomicLong(0)
    private var sourceBannerDismissJob: Job? = null
    /** Automatic device-first navigation must never override a tab chosen by the user. */
    private var tabSelectedThisSession = false

    fun getAllResolvedPatchFiles(): List<File> =
        cachedAllPatchFiles.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(cachedPatchesFile)

    /** Display names for each resolved patch file, ordered matching [getAllResolvedPatchFiles]. */
    fun getAllResolvedPatchSourceNames(): List<String> {
        val allSources = patchSourceManager.allSources.value
        val fromResult = cachedSourcesResult?.usableResolvedSources
            ?.map { PatchSourceNaming.resolveSourceName(file = it.patchFile, candidateName = it.source.name, sources = allSources) }
        if (!fromResult.isNullOrEmpty()) return fromResult

        val files = getAllResolvedPatchFiles()
        return files.map { f ->
            PatchSourceNaming.resolveSourceName(file = f, sources = allSources)
        }
    }

    /** Creates a [PatchEngine.Config] for simple patch mode with curated defaults. */
    suspend fun createSimplePatchConfig(
        apkInfo: ApkInfo,
        selectedSourceName: String? = null,
        allowIncompatible: Boolean = false,
    ): PatchEngine.Config {
        val inputFile = File(apkInfo.filePath)
        val engineConfigData = engineConfigRepository.loadConfig()
        val relevantSourceIds = cachedSourcesResult?.patchesBySource?.entries
            ?.filter { (srcId, patches) ->
                val matchesPkg = patches.any { p -> p.compatiblePackages.any { it.name == apkInfo.packageName } }
                if (selectedSourceName != null) {
                    val src = cachedSourcesResult?.resolved?.firstOrNull { it.source.id == srcId }?.source
                    matchesPkg && src?.name.equals(selectedSourceName, ignoreCase = true)
                } else {
                    matchesPkg
                }
            }
            ?.map { it.key }
            ?.toSet()

        val relevantResolved = if (!relevantSourceIds.isNullOrEmpty()) {
            cachedSourcesResult?.usableResolvedSources?.filter { it.source.id in relevantSourceIds }
        } else {
            null
        }

        val patchFiles = if (!relevantResolved.isNullOrEmpty()) {
            relevantResolved.mapNotNull { it.patchFile }
        } else {
            getAllResolvedPatchFiles()
        }
        val primaryPatchFile = patchFiles.firstOrNull()
            ?: throw IllegalStateException("No compatible patch source selected for this patch operation.")

        val outputPath = ApkOutputNaming.outputApkPath(
            inputApk = inputFile,
            patchesFile = primaryPatchFile,
            baseOutputDir = engineConfigData.resolvedDefaultOutputDirectory()
                ?: OriginalApkStore.shared.outputBaseFor(inputFile),
            appDisplayName = apkInfo.appName,
            appVersion = apkInfo.versionName,
        )

        val resolvedSources = if (!relevantResolved.isNullOrEmpty()) {
            relevantResolved
        } else {
            cachedSourcesResult?.usableResolvedSources
        }
        val allSources = patchSourceManager.allSources.value
        val sourcesSnapshot = if (!resolvedSources.isNullOrEmpty()) {
            resolvedSources.map { r ->
                val resolvedName = PatchSourceNaming.resolveSourceName(
                    file = r.patchFile,
                    candidateName = r.source.name,
                    sources = allSources
                )
                PatchedAppRecord.PatchedSourceSnapshot(
                    sourceId = r.source.id,
                    sourceName = resolvedName,
                    version = r.resolvedVersion
                        ?: r.patchFile?.name?.let { ApkOutputNaming.extractPatchesVersion(it) }
                        ?: "unknown",
                )
            }
        } else {
            patchFiles.map { f ->
                val resolvedName = PatchSourceNaming.resolveSourceName(file = f, sources = allSources)
                val matchingSource = allSources.firstOrNull { it.name.equals(resolvedName, ignoreCase = true) }
                PatchedAppRecord.PatchedSourceSnapshot(
                    sourceId = matchingSource?.id ?: resolvedName,
                    sourceName = resolvedName,
                    version = ApkOutputNaming.extractPatchesVersion(f.name) ?: "unknown",
                )
            }
        }

        // Independently narrow only those sources that actually split
        // this package into distinct device form factors.
        val bySource = cachedSourcesResult?.patchesBySource
        val availableSources = when {
            bySource == null -> listOf(cachedPatches)
            relevantSourceIds.isNullOrEmpty() -> bySource.values
            else -> bySource.filterKeys { it in relevantSourceIds }.values
        }
        val buildPatches = withContext(Dispatchers.IO) {
            availableSources.forBuildIn(apkInfo.packageName, inputFile).flatten()
        }
        val candidatePatches = if (allowIncompatible) {
            buildPatches.filter { it.isUniversal || it.isCompatibleWith(apkInfo.packageName) }
        } else {
            val matchingVersion = buildPatches.filter {
                it.isUniversal || it.isCompatibleWith(apkInfo.packageName, apkInfo.versionName)
            }
            matchingVersion.ifEmpty {
                buildPatches.filter { it.isUniversal || it.isCompatibleWith(apkInfo.packageName) }
            }
        }

        val defaultPatches = candidatePatches.filter { it.isEnabled }.map { it.name }.toSet()

        return PatchEngine.Config(
            inputApk = inputFile,
            outputApk = outputPath,
            patchFiles = patchFiles,
            enabledPatches = defaultPatches,
            disabledPatches = emptySet(),
            exclusiveMode = false,
            forceCompatibility = true,
            failOnError = true,
            disablePurge = !engineConfigData.autoCleanupTempFiles,
            keystoreDetails = engineConfigData.toKeyStoreDetails(),
            recordHistory = true,
            saveOriginalApk = engineConfigData.resolvedOriginalApkMode(),
            appDisplayName = apkInfo.appName,
            historyMetadata = PatchEngine.HistoryMetadata(
                originalPackageName = apkInfo.packageName,
                displayName = apkInfo.appName,
                appVersion = apkInfo.versionName,
                sourcesSnapshot = sourcesSnapshot,
            ),
        )
    }

    /** The chosen APK, not historical patch metadata, is authoritative for re-patching. */
    suspend fun inspectRepatchInput(record: PatchedAppRecord, apkPath: String): String =
        withContext(Dispatchers.IO) {
            val selected = File(apkPath)
            require(selected.isFile && selected.length() >= 1024 && BundleFormats.isApkOrBundle(selected)) {
                "The selected APK is missing or invalid: ${selected.name}"
            }
            val inspected = ApkInspector.inspect(selected)
                ?: throw IllegalArgumentException("The selected APK manifest could not be read: ${selected.name}")
            verifiedRepatchVersion(record.packageName, inspected.packageName, inspected.versionName)
        }

    /** Creates a [PatchEngine.Config] for simple repatching from a prior [PatchedAppRecord]. */
    suspend fun createSimpleRepatchConfig(
        record: PatchedAppRecord,
        apkPath: String,
        patchFiles: List<File>,
        chosenSourceName: String? = null,
    ): PatchEngine.Config {
        val inputFile = File(apkPath)
        val selectedApkVersion = inspectRepatchInput(record, apkPath)
        val engineConfigData = engineConfigRepository.loadConfig()
        val primaryPatchFile = patchFiles.firstOrNull()
            ?: throw IllegalStateException("No compatible patch source selected for this patch operation.")

        val outputPath = ApkOutputNaming.outputApkPath(
            inputApk = inputFile,
            patchesFile = primaryPatchFile,
            baseOutputDir = engineConfigData.resolvedDefaultOutputDirectory()
                ?: OriginalApkStore.shared.outputBaseFor(inputFile)
                ?: File(record.outputApkPath).parentFile?.parentFile,
            appDisplayName = record.displayName,
            appVersion = selectedApkVersion,
        )

        val isDifferentSource = chosenSourceName != null &&
            record.sourcesSnapshot.none { it.sourceName.equals(chosenSourceName, ignoreCase = true) }

        val allSources = patchSourceManager.allSources.value
        val sourcesSnapshot = patchFiles.map { f ->
            val resolvedName = PatchSourceNaming.resolveSourceName(
                file = f,
                candidateName = chosenSourceName,
                sources = allSources
            )
            val matchingSrc = allSources.firstOrNull { it.name.equals(resolvedName, ignoreCase = true) }
            val matching = record.sourcesSnapshot.firstOrNull {
                PatchSourceNaming.sanitize(it.sourceName, allSources).equals(resolvedName, ignoreCase = true)
            }
            PatchedAppRecord.PatchedSourceSnapshot(
                sourceId = matching?.sourceId ?: matchingSrc?.id ?: resolvedName,
                sourceName = resolvedName,
                version = ApkOutputNaming.extractPatchesVersion(f.name) ?: matching?.version ?: "unknown",
            )
        }.ifEmpty {
            record.sourcesSnapshot.map {
                it.copy(sourceName = PatchSourceNaming.sanitize(it.sourceName, allSources))
            }
        }

        val enabledPatches = if (!isDifferentSource && record.patchSelectionByBundle.isNotEmpty()) {
            record.patchSelectionByBundle.values.flatten().toSet()
        } else {
            val allSources = patchSourceManager.allSources.value
            val targetSourceId = chosenSourceName?.let { name ->
                allSources.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id
            }
            val bySource = cachedSourcesResult?.patchesBySource
            val candidateSources = when {
                bySource == null -> listOf(cachedPatches)
                targetSourceId != null -> listOfNotNull(bySource[targetSourceId])
                    .ifEmpty { bySource.values.toList() }
                else -> bySource.values.toList()
            }
            val candidatePatches = withContext(Dispatchers.IO) {
                candidateSources.forBuildIn(record.packageName, inputFile).flatten()
            }
            val compatibleWithVersion = candidatePatches.filter { patch ->
                patch.isCompatibleWith(record.packageName, selectedApkVersion) && patch.isEnabled
            }
            val resolvedPatches = compatibleWithVersion.ifEmpty {
                candidatePatches.filter { patch ->
                    (patch.isUniversal || patch.isCompatibleWith(record.packageName)) && patch.isEnabled
                }
            }
            resolvedPatches.map { it.name }.toSet()
        }

        return PatchEngine.Config(
            inputApk = inputFile,
            outputApk = outputPath,
            patchFiles = patchFiles,
            enabledPatches = enabledPatches,
            disabledPatches = emptySet(),
            flatPatchOptions = if (isDifferentSource) emptyMap() else record.patchOptionValues,
            exclusiveMode = false,
            forceCompatibility = true,
            failOnError = true,
            disablePurge = !engineConfigData.autoCleanupTempFiles,
            keystoreDetails = engineConfigData.toKeyStoreDetails(),
            recordHistory = true,
            saveOriginalApk = engineConfigData.resolvedOriginalApkMode(),
            appDisplayName = record.displayName,
            historyMetadata = PatchEngine.HistoryMetadata(
                originalPackageName = record.packageName,
                displayName = record.displayName,
                appVersion = selectedApkVersion,
                sourcesSnapshot = sourcesSnapshot,
            ),
        )
    }

    /** Re-checks for updates; called after settings channel changes. */
    fun refreshUpdateCheck() {
        Logger.info("HomeVM: refreshUpdateCheck() called")
        viewModelScope.launch {
            updateCheckRepository.clearCache()
            val outcome = updateCheckRepository.checkUpdate()
            val info = (outcome as? AppUpdateCheck.Available)?.info
            val dismissed = configRepository.loadConfig().dismissedUpdateVersion
            Logger.info("HomeVM: refresh result, status=$outcome, dismissed=$dismissed")
            _uiState.value = _uiState.value.copy(
                updateInfo = info,
                updateCheckStatus = outcome,
                updateCheckFailureDismissed = false,
                dismissedUpdateVersion = dismissed,
                updateBannerSessionDismissed = false,
            )
        }
    }

    /** Dismiss the uncertain Custom-release check without claiming it is current. */
    fun dismissUpdateCheckFailure() {
        _uiState.value = _uiState.value.copy(updateCheckFailureDismissed = true)
    }

    /** Dismisses the update banner for the current session. */
    fun dismissUpdateForSession() {
        _uiState.value = _uiState.value.copy(updateBannerSessionDismissed = true)
    }

    /** Persistently dismisses the multi-source intro hint. */
    fun dismissMultiSourceHint() {
        _uiState.value = _uiState.value.copy(showMultiSourceHint = false)
        viewModelScope.launch {
            configRepository.setMultiSourceHintDismissed()
        }
    }

    /** Completion is dismissible; an in-progress source operation is not. */
    fun dismissSourceUpdateBanner() {
        if (_uiState.value.sourceUpdateBanner.status != SourceUpdateStatus.Success) return
        sourceBannerDismissJob?.cancel()
        _uiState.update { state ->
            state.copy(sourceUpdateBanner = state.sourceUpdateBanner.copy(visible = false))
        }
    }

    /** Dismisses the failed sources banner for the current failure set. */
    fun dismissSourcesFailedBanner() {
        sourcesFailedBannerDismissed = true
        _uiState.value = _uiState.value.copy(showSourcesFailedBanner = false)
    }

    // Tracks the dismissed failure set; resets when the set of failed sources changes.
    private var lastFailedSourceIds: Set<String> = emptySet()
    private var sourcesFailedBannerDismissed: Boolean = false

    /** Installs a history APK only after an explicit exact-APK/device confirmation. */
    fun installPatchedApp(packageName: String, confirmation: DeviceInstallConfirmationRequest) {
        val record = patchedRecordsByPackage[packageName] ?: return
        val target = DeviceMonitor.state.value.captureOperationTarget() ?: return
        if (_uiState.value.installingPackage != null) return
        if (target.serial != confirmation.target.serial ||
            confirmation.packageName != record.installedPackageName ||
            !DeviceInstallConfirmationGate.matchesHistoryOutput(
                confirmation, record.outputApkPath, record.outputApkSha256, record.apkVersion
            )
        ) {
            showError("Install confirmation no longer matches this history APK or selected device.")
            return
        }
        _uiState.value = _uiState.value.copy(installingPackage = packageName)
        viewModelScope.launch {
            // Reconfirm exact patched APK identity before ADB is contacted. Never
            // install a moved, substituted or unverified output file by filename.
            val result: Result<Unit> = withContext(Dispatchers.IO) {
                val selected = DeviceMonitor.state.value.captureOperationTarget()
                if (selected?.serial != target.serial ||
                    !DeviceInstallConfirmationGate.stillMatches(confirmation, selected) ||
                    !DeviceInstallConfirmationGate.matchesHistoryOutput(
                        confirmation, record.outputApkPath, record.outputApkSha256, record.apkVersion
                    )
                ) {
                    Result.failure(IllegalStateException(
                        "Selected device or history APK changed after confirmation; installation cancelled."
                    ))
                } else when (val checked = PatchedApkRelinker().validate(record, File(record.outputApkPath))) {
                    is PatchedApkRelinkResult.Rejected -> Result.failure(IllegalStateException(checked.reason))
                    is PatchedApkRelinkResult.Success -> {
                        val adbPath = adbManager.findAdb()
                        if (adbPath.isNullOrBlank()) {
                            Result.failure(IllegalStateException("ADB is not available on this computer."))
                        } else if (DeviceMonitor.state.value.captureOperationTarget()?.serial != target.serial ||
                            !DeviceInstallConfirmationGate.matchesHistoryOutput(
                                confirmation, checked.apk.canonicalPath,
                                record.outputApkSha256, record.apkVersion
                            )
                        ) {
                            Result.failure(IllegalStateException(
                                "Device or APK changed before install; cancelled without ADB installation."
                            ))
                        } else {
                            AdbApkInstaller().install(
                                AdbInstallRequest(
                                    adbPath = adbPath,
                                    apk = File(checked.apk.canonicalPath),
                                    deviceSerial = target.serial,
                                    expectedPackageName = confirmation.packageName,
                                )
                            ).map { Unit }
                        }
                    }
                }
            }

            // Only successful installs can create a serial-specific receipt. A fresh
            // on-device checksum must still be checked before claiming an exact match.
            if (result.isSuccess) {
                runCatching {
                    DevicePatchDeploymentStore.shared.recordSuccessfulInstall(target.serial, record)
                }.onFailure { error ->
                    Logger.warn("Installation succeeded, but the per-device receipt could not be saved", error)
                }
            }

            // Configure app link routing if enabled.
            if (result.isSuccess) {
                val engineConfig = engineConfigRepository.loadConfig()
                if (engineConfig.autoRouteLinksAfterInstall) {
                    adbManager.setLinkHandling(
                        deviceId = target.serial,
                        patchedPackage = record.installedPackageName,
                        stockPackage = if (engineConfig.disableStockLinksAfterInstall) record.packageName else null,
                        enable = true,
                    )
                }
            }

            if (result.isSuccess) {
                DevicePackageMutations.notify(target.serial, record.installedPackageName)
            }
            val installError = result.exceptionOrNull()?.let {
                (it as? AdbException)?.getUserMessage() ?: getString(Res.string.home_install_failed, it.message ?: "")
            } ?: _uiState.value.error
            _uiState.value = _uiState.value.copy(
                installingPackage = null,
                error = installError,
            )
            refreshDeviceInfo()
        }
    }

    /**
     * Uninstalls the patched app for [packageName] from the selected device.
     * When [alsoForget] is true, deletes its history record as well.
     */
    fun uninstallPatchedApp(
        packageName: String,
        alsoForget: Boolean,
        deleteOriginal: Boolean = false,
        expectedOriginalPath: String? = null,
    ) {
        val record = patchedRecordsByPackage[packageName] ?: return
        val target = DeviceMonitor.state.value.captureOperationTarget() ?: return
        if (_uiState.value.uninstallingPackage != null) return
        _uiState.value = _uiState.value.copy(uninstallingPackage = packageName)
        viewModelScope.launch {
            val result = adbManager.uninstallApk(record.installedPackageName, target.serial)
            if (result.isSuccess) {
                runCatching {
                    DevicePatchDeploymentStore.shared.delete(target.serial, record.packageName)
                }.onFailure { error ->
                    Logger.warn("Uninstall succeeded, but the per-device receipt could not be cleared", error)
                }
            }
            if (result.isSuccess && alsoForget) {
                patchedAppStore.delete(packageName)
                if (deleteOriginal && expectedOriginalPath == record.inputApkPath &&
                    patchedAppStore.get(packageName) == null &&
                    !OriginalApkStore.shared.deleteUnreferencedAfterForget(record, expectedOriginalPath)
                ) {
                    Logger.warn("Kept original was not removed after confirmed uninstall; history or file changed.")
                }
            }
            if (result.isSuccess) {
                DevicePackageMutations.notify(target.serial, record.installedPackageName)
            }
            val uninstallError = result.exceptionOrNull()?.let {
                (it as? AdbException)?.getUserMessage() ?: getString(Res.string.home_uninstall_failed, it.message ?: "")
            } ?: _uiState.value.error
            _uiState.value = _uiState.value.copy(
                uninstallingPackage = null,
                error = uninstallError,
            )
            refreshDeviceInfo()
        }
    }

    fun setSortMode(mode: HomeAppSortMode) {
        if (_uiState.value.sortMode == mode) return
        _uiState.value = _uiState.value.copy(sortMode = mode)
        viewModelScope.launch { configRepository.setHomeAppSortMode(mode.name) }
    }

    /** Switches the home apps tab and persists the preference. */
    fun setAppListFilter(filter: AppListFilter) {
        tabSelectedThisSession = true
        if (_uiState.value.appListFilter == filter) return
        _uiState.value = _uiState.value.copy(appListFilter = filter)
        viewModelScope.launch { configRepository.setHomeAppListFilter(filter.name) }
    }

    /** Remembers the preferred patch source for a package in Simple mode. */
    fun setPreferredPatchSource(packageName: String, sourceName: String) {
        val currentMap = _uiState.value.preferredPatchSourceByPackage
        if (currentMap[packageName] == sourceName) return
        _uiState.value = _uiState.value.copy(
            preferredPatchSourceByPackage = currentMap + (packageName to sourceName)
        )
        viewModelScope.launch {
            configRepository.setPreferredPatchSource(packageName, sourceName)
        }
    }

    /** Switches the active top-level page between Sources and Apps. */
    fun selectPage(page: HomePage) {
        if (_uiState.value.selectedPage == page) return
        _uiState.value = _uiState.value.copy(selectedPage = page)
    }

    /** Persistently dismisses the update banner for the current version. */
    fun dismissUpdateForVersion() {
        val target = _uiState.value.updateInfo?.latestVersion ?: return
        _uiState.value = _uiState.value.copy(dismissedUpdateVersion = target)
        viewModelScope.launch {
            configRepository.setDismissedUpdateVersion(target)
        }
    }

    // Tracks the last loaded version to avoid unnecessary reloads.
    private var lastLoadedVersion: String? = null
    // Pinned version snapshot from the last load used to detect version preference changes.
    private var lastLoadedVersionsBySource: Map<String, SourceVersionPref> = emptyMap()

    /** Loads patches from all enabled sources and aggregates their supported apps. */
    private val updateMetadataGeneration = UpdateMetadataGenerationGuard()

    private fun loadPatchesAndSupportedApps(forceRefresh: Boolean = false) {
        val sourceEpoch = sourceReloadEpoch.incrementAndGet()
        loadJob?.cancel()
        sourceBannerDismissJob?.cancel()
        updateMetadataGeneration.next()
        latestResolvedApps = null
        latestUpdateEvidenceSnapshot = null
        loadJob = viewModelScope.launch {
            if (forceRefresh) changelogRepository.invalidate()
            _uiState.value = _uiState.value.copy(
                isLoadingPatches = true,
                patchLoadError = null,
                showSourcesFailedBanner = false,
                onlyLegacySourcesFailed = false,
                sourceUpdateBanner = SourceUpdateBannerState(),
            )

            try {
                val enabled = patchSourceManager.getEnabledRepositories()
                if (enabled.isEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        isLoadingPatches = false,
                        patchLoadError = getString(Res.string.home_no_sources_enabled)
                    )
                    return@launch
                }

                // Source resolution is separate from app/patched-app update evidence.
                _uiState.update { state ->
                    state.copy(sourceUpdateBanner = SourceUpdateBannerState(
                        visible = true,
                        status = SourceUpdateStatus.Updating,
                        completed = 0,
                        total = enabled.size,
                        activeSourceName = enabled.first().first.name,
                    ))
                }
                // Load per-source version preferences.
                val prefs = configRepository.getSourceVersionPrefs()
                lastLoadedVersionsBySource = prefs
                val result = EnabledSourcesLoader.loadAll(
                    enabled = enabled,
                    prefsBySource = prefs,
                    excludedMppPatterns = engineConfigRepository.loadConfig().excludedMppPatterns,
                    forceRefresh = forceRefresh,
                    onSourceProgress = { event ->
                        _uiState.update { state ->
                            if (sourceReloadEpoch.get() != sourceEpoch) state
                            else state.copy(sourceUpdateBanner = state.sourceUpdateBanner.progress(event))
                        }
                    },
                )

                if (!result.anyLoaded) {
                    result.logIfFailed()
                    val firstThrowable = result.loaded.perSource.firstNotNullOfOrNull { it.error }
                    val firstError = result.resolved.firstNotNullOfOrNull { it.getUserErrorMessage() }
                        ?: firstThrowable?.let { humanizePatchLoadError(it) }
                        ?: getString(Res.string.error_could_not_load_patches)
                    val friendlyError = if (firstError.contains("zip", ignoreCase = true) || firstError.contains("END header", ignoreCase = true)) {
                        getString(Res.string.home_patch_file_corrupted)
                    } else {
                        firstError
                    }
                    result.loaded.perSource.filter { !it.isSuccess }.forEach { src ->
                        val err = src.error
                        if (err != null) {
                            Logger.error("Patch source '${src.sourceName}' failed to load", err)
                        }
                    }
                    // Preserve diagnostics but never carry forward previously
                    // qualified file paths after a failed source reload.
                    cachedPatches = emptyList()
                    cachedPatchesFile = null
                    cachedAllPatchFiles = emptyList()
                    cachedSourcesResult = result
                    _uiState.value = _uiState.value.copy(
                        isLoadingPatches = false,
                        patchLoadError = friendlyError,
                        sourceUpdateBanner = SourceUpdateBannerState(),
                    )
                    return@launch
                }

                cachedPatches = result.unionPatches
                // Files are eligible only after a successful real patch class load.
                val usableResolved = result.usableResolvedSources
                val firstResolved = usableResolved.firstOrNull()
                cachedPatchesFile = firstResolved?.patchFile
                cachedAllPatchFiles = usableResolved.mapNotNull { it.patchFile }
                lastLoadedVersion = firstResolved?.resolvedVersion
                cachedSourcesResult = result

                // Reading bundle manifests opens each .mpp; do it off the UI thread.
                val effectiveNames = withContext(Dispatchers.IO) {
                    usableResolved.mapNotNull { (source, file) ->
                        if (file == null) return@mapNotNull null
                        val manifestName = runCatching { java.util.jar.JarFile(file).use { it.manifest?.mainAttributes?.getValue("Name") } }.getOrNull()
                        val effectiveName = manifestName?.takeUnless { it.isBlank() || PatchSourceNaming.isRawOrCorruptedName(it) }
                            ?: PatchSourceNaming.suggestNameFromUrl(source.url)
                            ?: source.name
                        source.id to effectiveName
                    }
                }
                for ((sourceId, effectiveName) in effectiveNames) {
                    if (!PatchSourceNaming.isRawOrCorruptedName(effectiveName)) {
                        patchSourceManager.syncSourceNameIfChanged(sourceId, effectiveName)
                    }
                }

                val (supportedApps, patchedStates, sortedRecords, updateInfoMap) = withContext(Dispatchers.IO) {
                    val apps = SupportedAppCatalog.extractSupportedAppsFromMetadata(result.unionPatches)
                    val states = computePatchedStates(apps)
                    val records = sortedPatchedRecords()
                    val updates = buildUpdateInfoMap(apps)
                    AppCatalogData(apps, states, records, updates)
                }

                Logger.info(
                    "Loaded ${supportedApps.size} supported apps from " +
                            "${usableResolved.size} source(s): " +
                            supportedApps.map { it.displayName }
                )

                // Consider offline only when all resolved sources used cache fallback.
                val resolvedSources = usableResolved
                val isOffline = resolvedSources.isNotEmpty() && resolvedSources.all { it.isOffline }
                val displayVersion = firstResolved?.resolvedVersion
                val sourceName = if (result.resolved.size == 1) {
                    firstResolved?.source?.name ?: patchSourceManager.getActiveSourceName()
                } else {
                    val count = usableResolved.size
                    getPluralString(Res.plurals.count_sources, count, count)
                }

                latestResolvedApps = null // Invalidate eager-resolved apps cache

                // Track failed source IDs across resolve and load phases for error banner.
                val failedSourceIds = buildSet {
                    result.resolved.forEach { if (it.error != null) add(it.source.id) }
                    result.loaded.perSource.forEach { if (!it.isSuccess) add(it.sourceId) }
                }
                val onlyLegacySourcesFailed = onlyLegacyPatcherFailures(
                    failedSourceIds,
                    result.loaded.perSource.associate { it.sourceId to it.error },
                )
                if (failedSourceIds.isNotEmpty()) {
                    // Log failure details for troubleshooting.
                    val details = buildList {
                        result.resolved.forEach { r -> r.error?.let { add("${r.source.name}: $it") } }
                        result.loaded.perSource.forEach { s ->
                            if (!s.isSuccess) {
                                val err = s.error
                                add("${s.sourceName}: ${err?.readableMessage() ?: "failed to load"}")
                                if (err != null) {
                                    Logger.error("Patch source '${s.sourceName}' failed to load", err)
                                }
                            }
                        }
                    }
                    Logger.warn("Some patch sources failed to load, ${details.joinToString("; ")}")
                }
                if (failedSourceIds != lastFailedSourceIds) {
                    sourcesFailedBannerDismissed = false
                    lastFailedSourceIds = failedSourceIds
                }

                _uiState.value = _uiState.value.copy(
                    isLoadingPatches = false,
                    isOffline = isOffline,
                    supportedApps = supportedApps,
                    patchedStates = patchedStates,
                    patchedRecords = sortedRecords,
                    updateInfoByPackage = updateInfoMap,
                    patchesVersion = displayVersion,
                    patchesChannel = firstResolved?.channel,
                    patchSourceName = sourceName,
                    patchLoadError = null,
                    showSourcesFailedBanner = failedSourceIds.isNotEmpty() && !sourcesFailedBannerDismissed,
                    failedSourcesCount = failedSourceIds.size,
                    onlyLegacySourcesFailed = onlyLegacySourcesFailed,
                    failedSourceIds = failedSourceIds,
                    sourceUpdateBanner = _uiState.value.sourceUpdateBanner.finished(
                        usableSources = usableResolved.size,
                        failedSources = failedSourceIds.size,
                    ),
                )
                if (_uiState.value.sourceUpdateBanner.status == SourceUpdateStatus.Success &&
                    _uiState.value.sourceUpdateBanner.visible
                ) {
                    sourceBannerDismissJob = viewModelScope.launch {
                        delay(3_000)
                        if (sourceReloadEpoch.get() == sourceEpoch) {
                            _uiState.update { state ->
                                if (state.sourceUpdateBanner.status == SourceUpdateStatus.Success)
                                    state.copy(sourceUpdateBanner = state.sourceUpdateBanner.copy(visible = false))
                                else state
                            }
                        }
                    }
                }
                refreshDeviceInfo() // Refresh device layer after records load
                reanalyzeSelectedApk()
                eagerlyResolveLatestApps() // Update info against latest patch versions
            } catch (e: CancellationException) {
                // Ignore normal coroutine cancellation so state is not overwritten.
                throw e
            } catch (e: Throwable) {
                // Catch Throwable (including LinkageError from newer patchers) to avoid hung loading.
                Logger.error("Failed to load patches and supported apps", e)
                _uiState.value = _uiState.value.copy(
                    isLoadingPatches = false,
                    patchLoadError = humanizePatchLoadError(e),
                    sourceUpdateBanner = SourceUpdateBannerState(),
                )
            }
        }
    }

    /** Last-loaded patched-app records keyed by package. */
    private var patchedRecordsByPackage: Map<String, PatchedAppRecord> = emptyMap()

    /** The patched-app record for [packageName], or null if never patched. */
    fun getPatchedRecord(packageName: String): PatchedAppRecord? =
        patchedRecordsByPackage[packageName]

    /** Computes patch and app-version freshness for [record] against current sources. */
    fun recallUpdateInfo(record: PatchedAppRecord): RecallUpdateInfo =
        recallUpdateInfo(record, _uiState.value.supportedApps)

    /** Precomputes update info for all patched records. */
    private fun buildUpdateInfoMap(
        apps: List<SupportedApp>,
        proofSources: EnabledSourcesLoader.Result? = latestUpdateEvidenceSnapshot ?: cachedSourcesResult,
    ): Map<String, RecallUpdateInfo> = patchedRecordsByPackage.values.associate {
        it.packageName to recallUpdateInfo(it, apps, proofSources)
    }

    // Read-only latest-source evidence. Never replace selected/pinned patch inputs.
    private var latestResolvedApps: List<SupportedApp>? = null
    private var latestUpdateEvidenceSnapshot: EnabledSourcesLoader.Result? = null

    /** Background-resolves the latest patches to preview available app upgrades. */
    private fun eagerlyResolveLatestApps() {
        val anyBehind = cachedSourcesResult?.usableResolvedSources?.any {
            it.patchFile != null && it.resolvedVersion != null &&
                isNewerVersion(it.latestAvailableVersion ?: it.resolvedVersion, it.resolvedVersion)
        } == true
        if (!anyBehind || patchedRecordsByPackage.isEmpty()) return
        val generation = updateMetadataGeneration.next()
        val sourceEpoch = sourceReloadEpoch.get()
        viewModelScope.launch {
            try {
                val enabled = patchSourceManager.getEnabledRepositories()
                val result = EnabledSourcesLoader.loadAll(
                    enabled, emptyMap(), engineConfigRepository.loadConfig().excludedMppPatterns,
                )
                if (!updateMetadataGeneration.isCurrent(generation) ||
                    sourceReloadEpoch.get() != sourceEpoch || !result.anyLoaded) return@launch
                // Recheck actual latest signed MPP contents, not just version tags.
                val (apps, states, updateInfo) = withContext(Dispatchers.IO) {
                    val a = SupportedAppCatalog.extractSupportedAppsFromMetadata(result.unionPatches)
                    val st = computePatchedStates(a, result)
                    val u = buildUpdateInfoMap(a, result)
                    Triple(a, st, u)
                }
                if (!updateMetadataGeneration.isCurrent(generation) ||
                    sourceReloadEpoch.get() != sourceEpoch) return@launch
                latestUpdateEvidenceSnapshot = result
                latestResolvedApps = apps
                _uiState.value = _uiState.value.copy(
                    patchedStates = states, updateInfoByPackage = updateInfo,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.error("Eager latest-patch resolve failed", e)
            }
        }
    }

    private fun recallUpdateInfo(
        record: PatchedAppRecord,
        apps: List<SupportedApp>,
        proofSources: EnabledSourcesLoader.Result? = latestUpdateEvidenceSnapshot ?: cachedSourcesResult,
    ): RecallUpdateInfo {
        val current = proofSources?.usableResolvedSources.orEmpty()
        // Match historical identity against ALL configured sources, including disabled
        // and failed ones. A failed 404 source cannot be identified from usable files.
        val allSources = patchSourceManager.allSources.value
        val identities = allSources.map { it.id to it.name }
        val changedSources = relevantSourceUpdates[record.packageName].orEmpty()
        val incompleteSources = incompleteSourceChecks[record.packageName].orEmpty()
        val checkedSources = checkedSourceChecks[record.packageName].orEmpty()
        val sources = recordedPatchSourcesInUse(record).map { snap ->
                val id = matchHistoricalSourceId(snap, identities)
                val resolved = current.firstOrNull { it.source.id == id }
                val configured = allSources.firstOrNull { it.id == id }
                val resolvedAttempt = proofSources?.resolved?.firstOrNull { it.source.id == id }
                val loadedAttempt = proofSources?.loaded?.perSource?.firstOrNull { it.sourceId == id }
                val cleanName = resolved?.source?.name ?: configured?.name
                    ?: PatchSourceNaming.sanitize(snap.sourceName, allSources)
                val latest = resolved?.latestAvailableVersion ?: resolved?.resolvedVersion
                // A successfully loaded bundle does not itself prove this APP was checked.
                val scoped = resolved != null && snap.sourceId in checkedSources &&
                    snap.sourceId !in incompleteSources
                val sourceChannel = when (resolved?.channel) {
                    PatchResolver.Channel.STABLE -> HomePatchBundleChannel.STABLE
                    PatchResolver.Channel.PRERELEASE -> HomePatchBundleChannel.DEV
                    PatchResolver.Channel.LOCAL -> HomePatchBundleChannel.LOCAL
                    else -> HomePatchBundleChannel.UNKNOWN
                }
                val sourceIssue = historicalSourceIssue(
                    configured = configured != null,
                    enabled = configured?.enabled == true,
                    resolved = resolved != null,
                    error = resolvedAttempt?.error ?: loadedAttempt?.error?.message,
                    offline = resolved?.isOffline == true,
                    compatiblePatches = id != null && sourceContainsCompatiblePackage(
                        proofSources?.patchesBySource?.get(id), record.packageName,
                    ),
                    scopedCheckComplete = scoped,
                    channelKnown = sourceChannel != HomePatchBundleChannel.UNKNOWN,
                )
                RecallUpdateInfo.SourceUpdate(
                    name = cleanName,
                    usedVersion = snap.version,
                    resolvedVersion = resolved?.resolvedVersion,
                    latestAvailableVersion = latest,
                    outdated = isNewerVersion(latest, snap.version),
                    hasRelevantChanges = snap.sourceId in changedSources,
                    sourceId = snap.sourceId,
                    checkIncomplete = sourceIssue != null,
                    channel = sourceChannel,
                    metadataKnown = sourceIssue == null,
                    sourceIssue = sourceIssue,
                )
            }
        val app = apps.find { it.packageName == record.packageName }
        val used = record.apkVersion
        val (suggested, channel) = suggestedAppVersion(app, used)
        val latestStable = app?.recommendedVersion
        // Check if the current version remains supported.
        val usedSupported = app?.recommendedVersion == null ||
            app.supportedVersions.any { it.equals(used, ignoreCase = true) } ||
            app.experimentalVersions.any { it.equals(used, ignoreCase = true) }
        return RecallUpdateInfo(
            sources = sources,
            appUsedVersion = used,
            appChannel = channel,
            appSuggestedVersion = suggested,
            appOutdated = isNewerVersion(suggested, used),
            appUsedSupported = usedSupported,
            latestStableVersion = latestStable,
            stableUpdateAvailable = isNewerVersion(latestStable, used),
            metadataResolution = if (app != null) UpdateMetadataResolution.READY else UpdateMetadataResolution.UNAVAILABLE,
        )
    }

    /** Determines the suggested app version to target, preserving the release channel previously used. */
    private fun suggestedAppVersion(
        app: SupportedApp?,
        used: String,
    ): Pair<String?, RecallUpdateInfo.AppChannel> {
        if (app == null) return null to RecallUpdateInfo.AppChannel.UNKNOWN
        val target = selectSupportedAppTarget(
            stableVersion = app.recommendedVersion,
            experimentalVersions = app.experimentalVersions,
            currentVersion = used,
        )
        return target.version to when (target.channel) {
            SupportedTargetChannel.STABLE -> RecallUpdateInfo.AppChannel.STABLE
            SupportedTargetChannel.EXPERIMENTAL -> RecallUpdateInfo.AppChannel.EXPERIMENTAL
        }
    }

    /**
     * Read-only verification of a relocated patched APK before updating history.
     * A selected path never bypasses exact package, version, byte length or SHA-256.
     */
    fun relinkPatchedApk(
        packageName: String,
        selectedPath: String,
        onSuccess: (PatchedAppRecord) -> Unit = {},
    ) {
        viewModelScope.launch {
            val current = patchedAppStore.get(packageName)
            if (current == null) {
                showError("The saved patched-app record is no longer available.")
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                PatchedApkRelinker().validate(current, File(selectedPath))
            }
            when (result) {
                is PatchedApkRelinkResult.Rejected -> showError(result.reason)
                is PatchedApkRelinkResult.Success -> {
                    val updated = current.copy(
                        outputApkPath = result.apk.canonicalPath,
                        outputApkSize = result.apk.sizeBytes,
                    )
                    patchedAppStore.upsert(updated)
                    val stored = patchedAppStore.get(packageName)
                    if (stored?.outputApkPath != updated.outputApkPath) {
                        showError("The verified APK was found, but updating the saved history failed.")
                    } else {
                        onSuccess(stored)
                    }
                }
            }
        }
    }

    /** Removes [packageName] from patched app history and updates state. */
    fun forgetPatchedApp(
        packageName: String,
        deleteOriginal: Boolean = false,
        expectedOriginalPath: String? = null,
    ) {
        viewModelScope.launch {
            val record = patchedAppStore.get(packageName) ?: return@launch
            patchedAppStore.delete(packageName)
            if (deleteOriginal && expectedOriginalPath == record.inputApkPath &&
                patchedAppStore.get(packageName) == null &&
                !OriginalApkStore.shared.deleteUnreferencedAfterForget(record, expectedOriginalPath)
            ) {
                Logger.warn("Kept original was not removed after confirmed forget; history or file changed.")
            }
        }
    }

    /** Refreshes patched state and device status from cache without reloading patches. */
    private fun refreshPatchedState() {
        viewModelScope.launch {
            val (states, records, updates) = withContext(Dispatchers.IO) {
                val apps = latestResolvedApps ?: _uiState.value.supportedApps
                val st = computePatchedStates(apps)
                val rec = sortedPatchedRecords()
                val up = buildUpdateInfoMap(apps)
                Triple(st, rec, up)
            }
            _uiState.value = _uiState.value.copy(
                patchedStates = states,
                patchedRecords = records,
                updateInfoByPackage = updates,
            )
            refreshDeviceInfo()
        }
    }

    /** Returns patched records sorted with the most recent first. */
    private fun sortedPatchedRecords(): List<PatchedAppRecord> =
        patchedRecordsByPackage.values.sortedByDescending { it.patchedAt }

    private suspend fun computePatchedStates(
        apps: List<SupportedApp>,
        proofSources: EnabledSourcesLoader.Result? = latestUpdateEvidenceSnapshot ?: cachedSourcesResult,
    ): Map<String, PatchedAppState> = try {
        val records = patchedAppStore.getAll().associateBy { it.packageName }
        patchedRecordsByPackage = records
        // Compare stable source IDs instead of mutable source display names.
        val relevant = mutableMapOf<String, Set<String>>()
        val incomplete = mutableMapOf<String, Set<String>>()
        val checked = mutableMapOf<String, Set<String>>()
        val states = apps.associate { app ->
            val record = records[app.packageName]
            val output = record?.let { File(it.outputApkPath) }
            val proof = if (record == null) PatchSourceAssessment()
                else relevantUpdatedSources(record, app, proofSources)
            if (proof.changed.isNotEmpty()) relevant[app.packageName] = proof.changed
            if (proof.unknown.isNotEmpty()) incomplete[app.packageName] = proof.unknown
            if (proof.checked.isNotEmpty()) checked[app.packageName] = proof.checked
            val sourceUpdate = proof.changed.isNotEmpty()
            app.packageName to when {
                record == null -> PatchedAppState.NEVER_PATCHED
                output?.exists() != true -> PatchedAppState.APK_MISSING
                // Verify output APK size matches original record.
                record.outputApkSize > 0 && output.length() != record.outputApkSize ->
                    PatchedAppState.MODIFIED_EXTERNALLY
                sourceUpdate -> PatchedAppState.PATCHED_WITH_UPDATES
                else -> PatchedAppState.PATCHED
            }
        }
        relevantSourceUpdates = relevant
        incompleteSourceChecks = incomplete
        checkedSourceChecks = checked
        states
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.error("Failed to compute patched-app states", e)
        emptyMap()
    }

    suspend fun apkVersionOf(path: String): String? = withContext(Dispatchers.IO) {
        try {
            parseApkManifest(File(path))?.versionName
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun activePatchSources(): List<ActivePatchSource> =
        cachedSourcesResult?.usableResolvedSources
            ?.map { ActivePatchSource(it.source.id, it.source.name, it.resolvedVersion) }
            ?: emptyList()

    /** Returns active patch sources relevant to a specific [PatchedAppRecord], preserving original source scoping. */
    fun activePatchSourcesFor(record: PatchedAppRecord): List<ActivePatchSource> {
        val allSources = patchSourceManager.allSources.value
        val relevantSnapshots = if (record.sourcesSnapshot.isNotEmpty()) {
            record.sourcesSnapshot.filter { snap ->
                val sel = record.patchSelectionByBundle[snap.sourceName]
                sel == null || sel.isNotEmpty()
            }
        } else emptyList()

        val recordedIds = relevantSnapshots.map { it.sourceId }.toSet()
        val recordedNames = relevantSnapshots.map { PatchSourceNaming.sanitize(it.sourceName, allSources) }.ifEmpty {
            record.patchSelectionByBundle.filterValues { it.isNotEmpty() }.keys.map { PatchSourceNaming.sanitize(it, allSources) }
        }.toSet()

        if (recordedIds.isEmpty() && recordedNames.isEmpty()) {
            return activePatchSources()
        }

        val allActive = activePatchSources()
        return allActive.filter { it.id in recordedIds || it.name in recordedNames }
    }

    /** Returns currently enabled patch sources that contain patches compatible with [packageName]. */
    fun compatiblePatchSourcesFor(packageName: String): List<ActivePatchSource> {
        val snapshot = cachedSourcesResult ?: return emptyList()
        val active = activePatchSources().associateBy { it.id }
        return snapshot.patchesBySource.entries
            .filter { (_, patches) ->
                patches.any { p -> p.compatiblePackages.any { it.name == packageName } }
            }
            .mapNotNull { (sourceId, _) -> active[sourceId] }
    }

    /** The patch source headers for [packageName], naming the loaded sources with patches for it. */
    fun patchSourceHeadersFor(packageName: String): PatchSourceHeaders? {
        val snapshot = cachedSourcesResult ?: return null
        val loaded = snapshot.usableResolvedSources
            .associate { it.source.id to (it.source to it.resolvedVersion) }
        return patchSourceHeaders(
            snapshot.patchesBySource.entries
                .filter { (_, patches) -> patches.any { p -> p.compatiblePackages.any { it.name == packageName } } }
                .mapNotNull { (sourceId, _) -> loaded[sourceId] }
        )
    }

    suspend fun availableBundleVersions(sourceName: String): List<BundleRelease> {
        val repo = patchSourceManager.getEnabledRepositories()
            .firstOrNull { (source, _) -> source.name == sourceName }
            ?.second
            ?: return emptyList()
        return repo.fetchReleases().getOrNull()
            ?.map { BundleRelease(it.tagName, it.isDevRelease()) }
            .orEmpty()
    }

    fun isBundleCached(sourceName: String, tag: String): Boolean {
        val repo = patchSourceManager.getEnabledRepositories()
            .firstOrNull { (source, _) -> source.name == sourceName }
            ?.second
            ?: return true
        return PatchCache.findCachedByVersion(repo.repoPath, tag) != null
    }

    private val bundleSupportCache = mutableMapOf<String, List<SupportedApp>>()

    suspend fun supportedAppFor(
        packageName: String,
        overrides: Map<String, BundleChoice>,
    ): BundleSupport {
        val resolvedByName = cachedSourcesResult?.resolved
            ?.associateBy { it.source.name }
            .orEmpty()

        var isCurrent = true
        val missing = mutableListOf<Pair<String, String>>()
        val inputs = mutableListOf<MultiSourceLoader.SourceInput>()

        for ((source, repo) in patchSourceManager.getEnabledRepositories()) {
            val resolved = resolvedByName[source.name]
            when (val choice = overrides[source.name]) {
                is BundleChoice.Version -> {
                    if (choice.tag != resolved?.resolvedVersion) isCurrent = false
                    val cached = repo?.let { PatchCache.findCachedByVersion(it.repoPath, choice.tag) }
                    when {
                        cached != null ->
                            inputs += MultiSourceLoader.SourceInput(source.id, source.name, cached)
                        repo == null -> resolved?.patchFile?.let {
                            inputs += MultiSourceLoader.SourceInput(source.id, source.name, it)
                        }
                        else -> missing += source.name to choice.tag
                    }
                }
                is BundleChoice.LocalFile -> {
                    isCurrent = false
                    File(choice.path).takeIf { it.exists() }?.let {
                        inputs += MultiSourceLoader.SourceInput(source.id, source.name, it)
                    }
                }
                null -> resolved?.patchFile?.let {
                    inputs += MultiSourceLoader.SourceInput(source.id, source.name, it)
                }
            }
        }

        if (isCurrent) {
            return BundleSupport(
                app = _uiState.value.supportedApps.firstOrNull { it.packageName == packageName },
                missing = emptyList(),
                isCurrent = true,
            )
        }
        if (missing.isNotEmpty()) return BundleSupport(null, missing, isCurrent = false)
        if (inputs.isEmpty()) return BundleSupport(null, emptyList(), isCurrent = false)

        val key = inputs.map { it.patchFile.absolutePath }.sorted().joinToString("|")
        val apps = bundleSupportCache.getOrPut(key) {
            SupportedAppCatalog.extractSupportedApps(MultiSourceLoader.load(inputs).allPatches)
        }
        return BundleSupport(
            app = apps.firstOrNull { it.packageName == packageName },
            missing = emptyList(),
            isCurrent = false,
        )
    }

    suspend fun downloadBundle(
        sourceName: String,
        tag: String,
        onProgress: (Float) -> Unit = {},
    ): Result<Unit> {
        val repo = patchSourceManager.getEnabledRepositories()
            .firstOrNull { (source, _) -> source.name == sourceName }
            ?.second
            ?: return Result.failure(IllegalStateException("No repository configured for source '$sourceName'"))
        val release = repo.fetchReleases().getOrNull()?.firstOrNull { it.tagName == tag }
            ?: return Result.failure(IllegalStateException("Release '$tag' not found in source '$sourceName'"))
        return repo.downloadPatches(release, onProgress).map { }
    }

    /** Resolves patch files scoped strictly to the sources recorded in [PatchedAppRecord.sourcesSnapshot] or [chosenSourceName]. */
    suspend fun resolvePatchFilesFor(
        record: PatchedAppRecord,
        overrides: Map<String, BundleChoice>,
        chosenSourceName: String? = null,
        onDownloadProgress: ((String, Float) -> Unit)? = null,
    ): Result<Pair<List<String>, List<String>>> {
        val allSources = patchSourceManager.allSources.value
        val allEnabled = patchSourceManager.getEnabledRepositories()
        val matching = if (chosenSourceName != null) {
            val sanitizedChosen = PatchSourceNaming.sanitize(chosenSourceName, allSources)
            allEnabled.filter { (source, _) ->
                source.name.equals(chosenSourceName, ignoreCase = true) ||
                source.name.equals(sanitizedChosen, ignoreCase = true)
            }
        } else {
            val activeSources = activePatchSourcesFor(record)
            val activeIds = activeSources.map { it.id }.toSet()
            val activeNames = activeSources.map { it.name }.toSet()
            allEnabled.filter { (source, _) -> source.id in activeIds || source.name in activeNames }
        }
        if (matching.isEmpty()) {
            val targetDesc = chosenSourceName ?: activePatchSourcesFor(record).joinToString { it.name }
            return Result.failure(
                PatchException(
                    "No enabled patch source matching '$targetDesc'",
                    Res.string.home_detail_no_compatible_source
                )
            )
        }
        return resolvePatchFilesInternal(matching, overrides, onDownloadProgress)
    }

    private suspend fun resolvePatchFilesInternal(
        enabled: List<Pair<PatchSource, PatchRepository?>>,
        overrides: Map<String, BundleChoice>,
        onDownloadProgress: ((String, Float) -> Unit)? = null,
    ): Result<Pair<List<String>, List<String>>> = try {
        val idByName = enabled.associate { (source, _) -> source.name to source.id }
        val localFiles = overrides.mapNotNull { (name, choice) ->
            (choice as? BundleChoice.LocalFile)?.let { name to File(it.path) }
        }.toMap()

        val prefs = overrides.mapNotNull { (name, choice) ->
            val id = idByName[name] ?: return@mapNotNull null
            (choice as? BundleChoice.Version)?.let {
                id to SourceVersionPref(mode = FollowMode.PINNED, pinnedTag = it.tag)
            }
        }.toMap()

        val result = EnabledSourcesLoader.loadAll(
            enabled.filterNot { (source, _) -> source.name in localFiles },
            prefs,
            engineConfigRepository.loadConfig().excludedMppPatterns,
            onDownloadProgress,
        )
        val usableIds = result.usableResolvedSources.map { it.source.id }.toSet()
        val rejected = enabled.filterNot { (source, _) -> source.name in localFiles }
            .map { it.first }.filter { it.id !in usableIds }
        if (rejected.isNotEmpty()) {
            val errors = rejected.joinToString("; ") { source ->
                val problem = result.loaded.perSource.firstOrNull { it.sourceId == source.id }?.error?.message
                    ?: result.resolved.firstOrNull { it.source.id == source.id }?.error
                    ?: "no compatible patches loaded"
                "${source.name}: $problem"
            }
            return Result.failure(IllegalStateException("Requested patch source unavailable: $errors"))
        }
        val resolvedOk = result.usableResolvedSources

        val files = mutableListOf<String>()
        val names = mutableListOf<String>()
        resolvedOk.forEach { r ->
            files += r.patchFile!!.absolutePath
            names += r.source.name
        }
        localFiles.forEach { (name, file) ->
            if (!file.isFile) {
                return Result.failure(PatchException("Patch file not found: ${file.name}", Res.string.error_patch_file_not_found, listOf(file.name)))
            }
            // A manually selected local MPP must pass the same load gate.
            val checked = MultiSourceLoader.load(listOf(MultiSourceLoader.SourceInput(name, name, file)))
                .perSource.single()
            if (!checked.isSuccess || checked.patches.isEmpty()) {
                return Result.failure(IllegalStateException(
                    "Selected patch bundle '$name' cannot be loaded: " +
                        (checked.error?.message ?: "no compatible patches")
                ))
            }
            files += file.absolutePath
            names += name
        }

        if (files.isEmpty()) {
            Result.failure(PatchException("Could not resolve patch files", Res.string.home_could_not_resolve_patch_files))
        } else {
            Result.success(files to names)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.error("Failed to resolve patch files with overrides", e)
        Result.failure(e)
    }

    private var relevantSourceUpdates: Map<String, Set<String>> = emptyMap()
    private var incompleteSourceChecks: Map<String, Set<String>> = emptyMap()
    private var checkedSourceChecks: Map<String, Set<String>> = emptyMap()

    private suspend fun relevantUpdatedSources(
        record: PatchedAppRecord,
        app: SupportedApp,
        proofSources: EnabledSourcesLoader.Result?,
    ): PatchSourceAssessment {
        val usable = proofSources?.usableResolvedSources.orEmpty()
        val identities = patchSourceManager.allSources.value.map { it.id to it.name }
        val names = appNameCandidates(app)
        val changed = mutableSetOf<String>()
        val unknown = mutableSetOf<String>()
        val checked = mutableSetOf<String>()
        for (snapshot in recordedPatchSourcesInUse(record)) {
            val sourceId = matchHistoricalSourceId(snapshot, identities)
            val resolved = usable.firstOrNull { it.source.id == sourceId }
            val latest = resolved?.latestAvailableVersion ?: resolved?.resolvedVersion
            // Announced newer tags do not establish APK compatibility.
            val newestBundleWasLoaded = resolved != null &&
                !isNewerVersion(latest, resolved.resolvedVersion)
            val hasCompatiblePatches = sourceId != null && newestBundleWasLoaded &&
                sourceContainsCompatibleRecordedBuild(
                    proofSources?.patchesBySource?.get(sourceId), record,
                )
            val needChangelog = resolved != null && !resolved.isOffline &&
                resolved.source.type != PatchSourceType.LOCAL &&
                !latest.isNullOrBlank() && isNewerVersion(latest, snapshot.version)
            val entries = if (needChangelog && names.isNotEmpty()) {
                changelogRepository.entriesFor(
                    resolved!!.source, resolved.channel == PatchResolver.Channel.PRERELEASE,
                )
            } else null
            when (assessScopedSourceChange(
                snapshot.version, latest, entries, names,
                unavailable = resolved == null || !hasCompatiblePatches || resolved.isOffline ||
                    resolved.source.type == PatchSourceType.LOCAL,
            )) {
                ScopedSourceChange.CHANGED -> {
                    changed += snapshot.sourceId
                    checked += snapshot.sourceId
                }
                ScopedSourceChange.UNKNOWN -> unknown += snapshot.sourceId
                ScopedSourceChange.NO_CHANGE -> checked += snapshot.sourceId
            }
        }
        return PatchSourceAssessment(changed, unknown, checked)
    }

    private fun appNameCandidates(app: SupportedApp): Set<String> = buildSet {
        app.displayName.takeIf { it.isNotBlank() }?.let { add(it) }
        add(SupportedApp.getDisplayName(app.packageName))
    }

    /** Invalidates obsolete asynchronous reads, including same-serial reselects. */
    @Volatile private var deviceRefreshGeneration: Long = 0
    private val deviceLabelDiscovery = DeviceAppDiscoveryService()
    private var deviceRefreshJob: Job? = null
    private var deviceLabelIndexJob: Job? = null
    @Volatile private var deviceLabelAttempt: Long = 0

    /** Rebuilds only the currently selected device's read-only inventory. */
    fun refreshDeviceInfo() {
        val generation = ++deviceRefreshGeneration
        val target = DeviceMonitor.state.value.captureOperationTarget()
        deviceRefreshJob?.cancel()
        deviceLabelIndexJob?.cancel()
        if (target != null && !tabSelectedThisSession &&
            _uiState.value.appListFilter != AppListFilter.DEVICE) {
            _uiState.value = _uiState.value.copy(appListFilter = AppListFilter.DEVICE)
        }
        // Also invalidate the SAME device's old snapshot during manual refresh.
        // It must never be presented as a freshly scanned inventory.
        _uiState.value = _uiState.value.copy(
            deviceAppInfo = emptyMap(),
            deviceInstalledAppInfo = emptyMap(),
            deviceInstalledPackages = emptySet(),
            deviceAppLabels = emptyMap(),
            deviceLabelIndexState = AppLabelIndexState.NOT_STARTED,
            deviceLabelIndexedCount = 0,
            deviceInventorySerial = null,
            deviceRefreshSerial = target?.serial,
            deviceRefreshStage = if (target == null) DeviceInventoryRefreshStage.IDLE
                else DeviceInventoryRefreshStage.READING_PACKAGES,
        )
        if (target == null) return
        deviceRefreshJob = viewModelScope.launch {
            var packagesForNames: Set<String>? = null
            val priorityNames = (patchedRecordsByPackage.values.map { it.installedPackageName } +
                _uiState.value.supportedApps.map { it.packageName }).distinct()
            try {
            val records = patchedRecordsByPackage.values
            val installed = adbManager.listInstalledPackages(target.serial).getOrNull() ?: run {
                // Report the failure; do not silently pretend this is an empty device.
                if (mayPublishDeviceScan(
                        DeviceMonitor.state.value.captureOperationTarget()?.serial,
                        target.serial, _uiState.value.deviceRefreshSerial,
                        _uiState.value.deviceRefreshStage, generation, deviceRefreshGeneration)) {
                    _uiState.value = _uiState.value.copy(
                        deviceRefreshStage = DeviceInventoryRefreshStage.FAILED)
                }
                return@launch
            }
            if (!shouldApplyDeviceResult(
                    activeSerial = DeviceMonitor.state.value.captureOperationTarget()?.serial,
                    resultSerial = target.serial, requestGeneration = generation,
                    currentGeneration = deviceRefreshGeneration)) return@launch
            _uiState.value = _uiState.value.copy(
                deviceRefreshStage = DeviceInventoryRefreshStage.READING_VERSIONS)
            val ourSignatureIds = morpheSignatureIds()
            // Key by original package, querying by installed package to handle renames.
            val info = records.associate { record ->
                val devicePkg = record.installedPackageName
                val outputExists = File(record.outputApkPath).exists()
                record.packageName to if (devicePkg !in installed) {
                    DeviceAppInfo(installed = false, installedVersion = null, installPending = outputExists)
                } else {
                    val snapshot = adbManager.getInstalledPackageSnapshot(target.serial, devicePkg)
                    val version = snapshot?.version
                    val sigId = snapshot?.signatureId
                    val signed = if (sigId == null || ourSignatureIds.isEmpty()) null else sigId in ourSignatureIds
                    val pending = outputExists && version != null && isNewerVersion(record.apkVersion, version)
                    DeviceAppInfo(installed = true, installedVersion = version, signedByMorphe = signed,
                        installPending = pending, updateOwnerPackage = snapshot?.updateOwnerPackage,
                        updateOwnerChecked = snapshot?.updateOwnerVerified == true,
                        androidVersionCode = snapshot?.versionCode)
                }
            }
            if (!shouldApplyDeviceResult(
                    activeSerial = DeviceMonitor.state.value.captureOperationTarget()?.serial,
                    resultSerial = target.serial,
                    requestGeneration = generation,
                    currentGeneration = deviceRefreshGeneration,
                )) return@launch
            // Publish the inventory immediately, then enrich supported apps in
            // small read-only batches. A large device must not leave Home blank.
            _uiState.value = _uiState.value.copy(
                deviceAppInfo = info,
                deviceInstalledAppInfo = projectHistoryInfoByInstalledPackage(records, info),
                deviceInstalledPackages = installed,
                deviceInventorySerial = target.serial,
            )
            _uiState.value = _uiState.value.copy(
                deviceRefreshStage = DeviceInventoryRefreshStage.VERIFYING_BUILDS)
            // Verify a saved local output against its actual installed single APK.
            // A receipt or matching version alone never upgrades a status to verified.
            val adbForVerification = adbManager.findAdb()
            if (adbForVerification != null) {
                val verifier = ReadOnlyDeviceBuildVerifier()
                for (record in records) {
                    if (!shouldApplyDeviceResult(
                            activeSerial = DeviceMonitor.state.value.captureOperationTarget()?.serial,
                            resultSerial = target.serial,
                            requestGeneration = generation,
                            currentGeneration = deviceRefreshGeneration,
                        )) return@launch
                    val state = _uiState.value.deviceAppInfo[record.packageName] ?: continue
                    // Read-only byte identity is independent of the *current* signing
                    // key; version, recorded SHA-256 and fresh local SHA-256 still gate it.
                    // Unknown or split device APKs remain unverified.
                    if (!canCheckRecordedDeviceApk(
                            state.installed, state.installedVersion,
                            record.apkVersion, record.outputApkSha256)) continue
                    val expected = record.outputApkSha256!!.lowercase()
                    val measuredLocal = withContext(Dispatchers.IO) {
                        FileChecksum.fingerprintOrNull(record.outputApkPath).first
                    }
                    if (measuredLocal != expected) continue
                    val observed = withContext(Dispatchers.IO) {
                        verifier.installedSingleApkSha256(
                            adbForVerification, target.serial, record.installedPackageName)
                    }
                    if (!shouldApplyDeviceResult(
                            activeSerial = DeviceMonitor.state.value.captureOperationTarget()?.serial,
                            resultSerial = target.serial,
                            requestGeneration = generation,
                            currentGeneration = deviceRefreshGeneration,
                        )) return@launch
                    if (observed != null) {
                        val verifiedState = state.copy(exactBuildVerified = observed == expected)
                        _uiState.value = _uiState.value.copy(
                            deviceAppInfo = _uiState.value.deviceAppInfo +
                                (record.packageName to verifiedState),
                            deviceInstalledAppInfo = _uiState.value.deviceInstalledAppInfo +
                                (record.installedPackageName to verifiedState),
                        )
                    }
                }
            }
            _uiState.value = _uiState.value.copy(
                deviceRefreshStage = DeviceInventoryRefreshStage.READING_CATALOG_APPS)
            // Scan installed ORIGINAL apps independently of renamed historical
            // Morphe packages. The legacy history map is keyed by original ID,
            // so it must not suppress a separate installed stock-package scan.
            val supportedNotInHistory = _uiState.value.supportedApps.filter { app ->
                app.packageName in installed &&
                    app.packageName !in _uiState.value.deviceInstalledAppInfo
            }
            for (batch in supportedNotInHistory.chunked(4)) {
                val additional = coroutineScope {
                    batch.map { app ->
                        async {
                            val snapshot = adbManager.getInstalledPackageSnapshot(target.serial, app.packageName)
                            val signed = if (snapshot?.signatureId == null || ourSignatureIds.isEmpty())
                                null else snapshot.signatureId in ourSignatureIds
                            app.packageName to DeviceAppInfo(
                                installed = true,
                                installedVersion = snapshot?.version,
                                signedByMorphe = signed,
                                updateOwnerPackage = snapshot?.updateOwnerPackage,
                                updateOwnerChecked = snapshot?.updateOwnerVerified == true,
                                androidVersionCode = snapshot?.versionCode,
                            )
                        }
                    }.awaitAll().toMap()
                }
                if (!shouldApplyDeviceResult(
                        activeSerial = DeviceMonitor.state.value.captureOperationTarget()?.serial,
                        resultSerial = target.serial,
                        requestGeneration = generation,
                        currentGeneration = deviceRefreshGeneration,
                    )) return@launch
                // Preserve other live UI fields, and publish each verified batch.
                _uiState.value = _uiState.value.copy(
                    // Do not overwrite the original-keyed PATCHED history state
                    // when the stock APK and renamed APK are both installed.
                    deviceAppInfo = _uiState.value.deviceAppInfo +
                        additional.filterKeys { it !in info },
                    deviceInstalledAppInfo = _uiState.value.deviceInstalledAppInfo + additional,
                )
            }
            packagesForNames = installed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.error("Read-only device inventory refresh failed", error)
                if (mayPublishDeviceScan(
                        DeviceMonitor.state.value.captureOperationTarget()?.serial,
                        target.serial, _uiState.value.deviceRefreshSerial,
                        _uiState.value.deviceRefreshStage, generation, deviceRefreshGeneration)) {
                    _uiState.value = _uiState.value.copy(
                        deviceAppInfo = emptyMap(), deviceInstalledAppInfo = emptyMap(),
                        deviceInstalledPackages = emptySet(),
                        deviceInventorySerial = null,
                        deviceRefreshStage = DeviceInventoryRefreshStage.FAILED,
                    )
                }
            } finally {
                if (mayPublishDeviceScan(
                        DeviceMonitor.state.value.captureOperationTarget()?.serial,
                        target.serial, _uiState.value.deviceRefreshSerial,
                        _uiState.value.deviceRefreshStage, generation, deviceRefreshGeneration)) {
                    _uiState.value = _uiState.value.copy(
                        deviceRefreshStage = DeviceInventoryRefreshStage.IDLE,
                        deviceRefreshSerial = null,
                    )
                }
            }

            // Main inventory finishes before read-only Android label indexing.
            packagesForNames?.takeIf { it.isNotEmpty() }?.let {
                startDeviceLabelIndex(target.serial, it, generation, priorityNames)
            }
        }
    }


    /** Re-run only name indexing, without rechecking versions, owners or APK signatures. */
    fun retryDeviceAppLabels() {
        val target = DeviceMonitor.state.value.captureOperationTarget() ?: return
        val state = _uiState.value
        if (state.deviceInventorySerial != target.serial ||
            state.deviceRefreshStage != DeviceInventoryRefreshStage.IDLE ||
            state.deviceInstalledPackages.isEmpty()) return
        val priority = (patchedRecordsByPackage.values.map { it.installedPackageName } +
            state.supportedApps.map { it.packageName }).distinct()
        startDeviceLabelIndex(target.serial, state.deviceInstalledPackages, deviceRefreshGeneration, priority)
    }

    /**
     * Separate cancelable name-only worker: keeps Home interactive on large
     * inventories and reuses the exact-device/user/install/locale label cache.
     */
    private fun startDeviceLabelIndex(
        serial: String,
        installed: Set<String>,
        generation: Long,
        priorityNames: List<String>,
    ) {
        deviceLabelIndexJob?.cancel()
        val attempt = ++deviceLabelAttempt
        fun mayApply(state: HomeUiState): Boolean = mayPublishDeviceLabelAttempt(
            activeSerial = DeviceMonitor.state.value.captureOperationTarget()?.serial,
            indexedSerial = serial,
            inventorySerial = state.deviceInventorySerial,
            indexedPackages = installed,
            inventoryPackages = state.deviceInstalledPackages,
            requestGeneration = generation,
            currentGeneration = deviceRefreshGeneration,
            requestAttempt = attempt,
            currentAttempt = deviceLabelAttempt,
        )
        _uiState.update { current ->
            if (mayApply(current)) current.copy(deviceLabelIndexState = AppLabelIndexState.INDEXING)
            else current
        }
        deviceLabelIndexJob = viewModelScope.launch {
            fun fail() {
                _uiState.update { current ->
                    if (mayApply(current)) current.copy(
                        deviceLabelIndexState = AppLabelIndexState.INCOMPLETE_RETRYABLE)
                    else current
                }
            }
            try {
                val adbForLabels = adbManager.findAdb()
                if (adbForLabels == null) { fail(); return@launch }
                runInterruptible(Dispatchers.IO) {
                    val initial = deviceLabelDiscovery.discoverLabelsOnly(adbForLabels, serial, installed)
                    if (initial.error != null) {
                        Logger.warn("Read-only Android app labels unavailable: " + initial.error)
                        fail()
                        return@runInterruptible
                    }
                    fun publish(snapshot: DeviceAppDiscoverySnapshot) {
                        if (Thread.currentThread().isInterrupted) {
                            throw java.util.concurrent.CancellationException("Label scan cancelled")
                        }
                        val labels = snapshot.apps.asSequence()
                            .filter { it.labelResolutionState == AppLabelResolutionState.RESOLVED }
                            .filter { it.displayName.isNotBlank() && it.displayName != it.packageName }
                            .associate { it.packageName to it.displayName }
                        _uiState.update { current ->
                            if (mayApply(current)) current.copy(
                                deviceAppLabels = labels,
                                deviceLabelIndexState = snapshot.labelIndexState,
                                deviceLabelIndexedCount = snapshot.indexedLabelCount,
                            ) else current
                        }
                    }
                    deviceLabelDiscovery.enrichLabels(
                        adbForLabels, initial, priorityPackages = { priorityNames }, onBatch = ::publish,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.warn("Read-only Android app labels failed: " + error.message)
                fail()
            }
        }
    }

    /** Returns signature IDs for default and custom keystores to identify Morphe-signed apps. */
    private suspend fun morpheSignatureIds(): Set<String> = keystoreService.getKnownSignatureIds()

    /** Returns the snapshot of the most recent multi-source load result. */
    fun getResolvedSourcesSnapshot(): EnabledSourcesLoader.Result? = cachedSourcesResult
    private var cachedSourcesResult: EnabledSourcesLoader.Result? = null

    /** Re-analyzes the selected APK against updated supported apps. */
    private suspend fun reanalyzeSelectedApk() {
        val file = _uiState.value.selectedApk ?: return
        val refreshed = withContext(Dispatchers.IO) { parseApkManifest(file) } ?: return
        _uiState.value = _uiState.value.copy(apkInfo = refreshed)
    }

    /** Retries loading patches and supported apps. */
    fun retryLoadPatches(forceRefresh: Boolean = false) {
        loadPatchesAndSupportedApps(forceRefresh = forceRefresh)
    }

    /** Reloads patches if version preferences changed while on another screen. */
    fun refreshPatchesIfNeeded() {
        viewModelScope.launch {
            val saved = configRepository.getSourceVersionPrefs()
            if (saved != lastLoadedVersionsBySource) {
                Logger.info("Patches versions changed across sources: $lastLoadedVersionsBySource -> $saved, reloading...")
                loadPatchesAndSupportedApps()
            }
        }
    }

    /** Returns the cached patches file. */
    fun getCachedPatchesFile(): File? = cachedPatchesFile

    fun onFileSelected(file: File) {
        viewModelScope.launch {
            Logger.info("File selected: ${file.absolutePath}")

            _uiState.value = _uiState.value.copy(isAnalyzing = true)

            val validationResult = withContext(Dispatchers.IO) {
                validateAndAnalyzeApk(file)
            }

            if (validationResult.isValid) {
                _uiState.value = _uiState.value.copy(
                    selectedApk = file,
                    apkInfo = validationResult.apkInfo,
                    error = null,
                    isReady = true,
                    isAnalyzing = false
                )
                Logger.info("APK analyzed successfully: ${validationResult.apkInfo?.appName ?: file.name}")
            } else {
                _uiState.value = _uiState.value.copy(
                    selectedApk = null,
                    apkInfo = null,
                    error = validationResult.getUserErrorMessage() ?: validationResult.errorMessage,
                    isReady = false,
                    isAnalyzing = false
                )
                Logger.warn("APK validation failed: ${validationResult.errorMessage}")
            }
        }
    }

    fun onFilesDropped(files: List<File>) {
        val apkFile = files.firstOrNull { BundleFormats.isApkOrBundle(it) }
        if (apkFile != null) {
            selectPage(HomePage.APPS)
            onFileSelected(apkFile)
        } else {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(
                    error = getString(Res.string.error_drop_valid_apk),
                    isReady = false
                )
            }
        }
    }

    fun clearSelection() {
        _uiState.value = _uiState.value.copy(
            selectedApk = null,
            apkInfo = null,
            error = null,
            isDragHovering = false,
            isReady = false,
            isAnalyzing = false
        )
        Logger.info("APK selection cleared")
    }

    fun showError(message: String) {
        _uiState.value = _uiState.value.copy(error = message)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun setDragHover(isHovering: Boolean) {
        _uiState.value = _uiState.value.copy(isDragHovering = isHovering)
    }

    private suspend fun validateAndAnalyzeApk(file: File): ApkValidationResult {
        if (!file.exists()) {
            return ApkValidationResult(
                isValid = false,
                errorMessage = "File does not exist: ${file.absolutePath}",
                errorRes = Res.string.home_validation_file_not_exist
            )
        }

        if (!file.isFile) {
            return ApkValidationResult(
                isValid = false,
                errorMessage = "Selected item is not a file: ${file.absolutePath}",
                errorRes = Res.string.home_validation_not_a_file
            )
        }

        if (!BundleFormats.isApkOrBundle(file)) {
            return ApkValidationResult(
                isValid = false,
                errorMessage = "Invalid APK file extension: ${file.name}",
                errorRes = Res.string.home_validation_invalid_extension
            )
        }

        if (file.length() < 1024) {
            return ApkValidationResult(
                isValid = false,
                errorMessage = "APK file is too small (${file.length()} bytes): ${file.name}",
                errorRes = Res.string.home_validation_file_too_small
            )
        }

        val apkInfo = parseApkManifest(file)

        return if (apkInfo != null) {
            ApkValidationResult(true, apkInfo = apkInfo)
        } else {
            ApkValidationResult(
                isValid = false,
                errorMessage = "Failed to parse APK manifest: ${file.name}",
                errorRes = Res.string.home_validation_parse_failed
            )
        }
    }

    /** Parses APK metadata directly from its manifest. */
    private suspend fun parseApkManifest(file: File): ApkInfo? {
        val inspection = ApkInspector.inspect(file) ?: run {
            Logger.warn(
                "Full APK manifest parse failed for ${file.name}. " +
                    "Falling back to limited-info mode (filename heuristics + fuzzy match)."
            )
            return parseApkManifestMinimal(file)
        }

        return try {
            val packageName = inspection.packageName
            val versionName = inspection.versionName ?: getString(Res.string.unknown)
            val versionCode = inspection.versionCode
            val minSdk = inspection.minSdkVersion

            val loadedApps = _uiState.value.supportedApps
            val dynamicSupportedApp = loadedApps.find { it.packageName == packageName }
            val isSupported = dynamicSupportedApp != null ||
                (loadedApps.isEmpty() && packageName in MorpheConstants.FALLBACK_PACKAGES)

            if (!isSupported) {
                Logger.warn("Unsupported package: $packageName, no compatible patches found")
            }

            // Prefer supported app display name, falling back to parsed label or package name.
            val appName = dynamicSupportedApp?.displayName
                ?: SupportedApp.resolveDisplayName(packageName, inspection.applicationLabel)

            val versionResolution = if (dynamicSupportedApp != null) {
                resolveVersionStatus(versionName, dynamicSupportedApp, versionCode)
            } else {
                VersionResolution(VersionStatus.UNKNOWN, null)
            }
            val suggestedVersion = versionResolution.suggestedVersion
            val versionStatus = versionResolution.status

            val architectures = inspection.architectures.toList()

            // TODO: Re-enable when checksums are provided via .mpp files
            val checksumStatus = ChecksumStatus.NotConfigured

            Logger.info(
                "Parsed APK: $packageName v${inspection.versionName ?: "unknown"}" +
                    (versionCode?.let { " build $it" } ?: "") +
                    " (recommended=$suggestedVersion, minSdk=$minSdk, archs=$architectures)"
            )

            ApkInfo(
                fileName = file.name,
                filePath = file.absolutePath,
                fileSize = file.length(),
                appName = appName,
                packageName = packageName,
                versionName = versionName,
                versionCode = versionCode,
                architectures = architectures,
                minSdk = minSdk,
                suggestedVersion = suggestedVersion,
                versionStatus = versionStatus,
                requiredBuildCodes = versionResolution.requiredBuildCodes,
                checksumStatus = checksumStatus,
                isUnsupportedApp = !isSupported
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.warn(
                "Full APK manifest parse failed for ${file.name}: ${e.message}. " +
                    "Falling back to limited-info mode (filename heuristics + fuzzy match)."
            )
            parseApkManifestMinimal(file)
        }
    }

    /** Fallback parser using filename heuristics and architecture inspection when full parse fails. */
    private suspend fun parseApkManifestMinimal(file: File): ApkInfo {
        val (packageFromName, versionFromName) = ApkOutputNaming.extractPackageAndVersionFromFilename(file.name)
        val supportedApps = _uiState.value.supportedApps

        // Match by exact package name first, falling back to fuzzy name matching.
        val matched = packageFromName
            ?.let { pkg -> supportedApps.firstOrNull { it.packageName == pkg } }
            ?: SupportedAppCatalog.fuzzyMatchApp(file.name, supportedApps)

        val packageName = packageFromName ?: matched?.packageName.orEmpty()
        val displayName = matched?.displayName
            ?: packageFromName?.substringAfterLast('.', "")
                ?.replaceFirstChar { it.uppercase() }
                ?.takeIf { it.isNotBlank() }
            ?: file.nameWithoutExtension

        val versionResolution = if (matched != null && versionFromName != null) {
            resolveVersionStatus(versionFromName, matched)
        } else {
            VersionResolution(VersionStatus.UNKNOWN, null)
        }

        val architectures = ApkInspector.extractArchitectures(file).toList()

        Logger.info(
            "Limited-info parse for ${file.name}: package=$packageName, " +
                "version=${versionFromName ?: "unknown"}, matched=${matched?.displayName ?: "none"}"
        )

        return ApkInfo(
            fileName = file.name,
            filePath = file.absolutePath,
            fileSize = file.length(),
            appName = displayName,
            packageName = packageName,
            versionName = versionFromName ?: getString(Res.string.unknown),
            architectures = architectures,
            minSdk = null,
            suggestedVersion = versionResolution.suggestedVersion,
            versionStatus = versionResolution.status,
            requiredBuildCodes = versionResolution.requiredBuildCodes,
            checksumStatus = ChecksumStatus.NotConfigured,
            isUnsupportedApp = matched == null,
            hasLimitedInfo = true,
        )
    }

    // TODO: Re-enable checksum verification when checksums are provided via .mpp files
    // private fun verifyChecksum(
    //     file: File, packageName: String, version: String,
    //     architectures: List<String>, recommendedVersion: String?
    // ): app.morphe.gui.util.ChecksumStatus { ... }


    // Subscribe only after all backing fields have been initialized. Main.immediate
    // StateFlow collectors can run synchronously inside launch(), including on AWT.

    init {
        viewModelScope.launch {
            val config = configRepository.loadConfig()
            val outcome = updateCheckRepository.checkUpdate()
            val info = (outcome as? AppUpdateCheck.Available)?.info
            val dismissed = config.dismissedUpdateVersion
            val multiSourceShouldShow = !config.multiSourceHintDismissed &&
                    patchSourceManager.getEnabledSourcesSync().size > 1
            _uiState.value = _uiState.value.copy(
                updateInfo = info,
                updateCheckStatus = outcome,
                updateCheckFailureDismissed = false,
                dismissedUpdateVersion = dismissed,
                showMultiSourceHint = multiSourceShouldShow,
                appListFilter = if (tabSelectedThisSession) _uiState.value.appListFilter
                    else if (DeviceMonitor.state.value.captureOperationTarget() != null) AppListFilter.DEVICE
                    else runCatching { AppListFilter.valueOf(config.homeAppListFilter) }
                        .getOrDefault(AppListFilter.ALL),
                sortMode = HomeAppSortMode.fromPreference(config.homeAppSortMode),
                preferredPatchSourceByPackage = config.preferredPatchSourceByPackage,
            )
        }

        // Refresh badges and device state when history changes.
        viewModelScope.launch {
            patchedAppStore.changes.collect { refreshPatchedState() }
        }

        // Refresh installed status for patched apps when the selected ADB device changes.
        viewModelScope.launch {
            DeviceMonitor.state
                .map { it.selectedDevice?.id to (it.selectedDevice?.isReady == true) }
                .distinctUntilChanged()
                .collect { refreshDeviceInfo() }
        }

        // Re-evaluate only the exact selected serial when another UI surface
        // successfully changes package state on that same endpoint.
        viewModelScope.launch {
            DevicePackageMutations.events.collect { mutation ->
                val selected = DeviceMonitor.state.value.selectedDevice
                if (selected?.id == mutation.deviceSerial && selected.isReady) {
                    deviceLabelDiscovery.invalidateLabel(mutation.deviceSerial, mutation.packageName)
                    refreshDeviceInfo()
                }
            }
        }

        // Load patches whenever expert mode becomes active.
        viewModelScope.launch {
            patchSourceManager.activeMode.collect {
                loadPatchesAndSupportedApps()
            }
        }

        viewModelScope.launch {
            patchSourceManager.sourceVersion.drop(1).collect {
                Logger.info("HomeVM: Source changed, reloading patches...")
                patchRepository = patchSourceManager.getActiveRepositorySync()
                localPatchFilePath = patchSourceManager.getLocalFilePath()
                isDefaultSource = patchSourceManager.isDefaultSource()
                lastLoadedVersion = null
                cachedPatchesFile = null
                cachedAllPatchFiles = emptyList()
                cachedPatches = emptyList()
                cachedSourcesResult = null
                // Preserve update banner and navigation state across source changes.
                val carried = _uiState.value
                _uiState.value = HomeUiState(
                    isDefaultSource = isDefaultSource,
                    updateInfo = carried.updateInfo,
                    updateCheckStatus = carried.updateCheckStatus,
                    updateCheckFailureDismissed = carried.updateCheckFailureDismissed,
                    dismissedUpdateVersion = carried.dismissedUpdateVersion,
                    updateBannerSessionDismissed = carried.updateBannerSessionDismissed,
                    selectedPage = carried.selectedPage,
                    appListFilter = carried.appListFilter,
                    sortMode = carried.sortMode,
                    preferredPatchSourceByPackage = carried.preferredPatchSourceByPackage,
                )
                loadPatchesAndSupportedApps()
            }
        }
    }

}

/** Active patch source details. */
data class ActivePatchSource(
    val id: String,
    val name: String,
    val resolvedVersion: String?,
)

data class BundleSupport(
    val app: SupportedApp?,
    val missing: List<Pair<String, String>>,
    val isCurrent: Boolean,
)

data class BundleRelease(
    val tag: String,
    val isDev: Boolean,
)

sealed interface BundleChoice {
    data class Version(val tag: String) : BundleChoice

    data class LocalFile(val path: String) : BundleChoice
}

enum class PatchedAppState {
    NEVER_PATCHED,
    PATCHED,
    PATCHED_WITH_UPDATES,
    /** Output APK exists but was modified externally. */
    MODIFIED_EXTERNALLY,
    APK_MISSING,
}

/** A repository version bump is not proof of an update for this app.
 *  A verified newer release and an available, matching scoped changelog are required.
 */
internal fun hasConfirmedScopedPatchChange(
    usedVersion: String,
    latestVersion: String?,
    entries: List<app.morphe.gui.util.ChangelogEntry>?,
    appNames: Set<String>,
): Boolean = latestVersion != null &&
    isNewerVersion(latestVersion, usedVersion) &&
    !entries.isNullOrEmpty() &&
    ChangelogParser.hasChangesFor(entries, usedVersion, appNames, latestVersion)

internal enum class ScopedSourceChange { CHANGED, NO_CHANGE, UNKNOWN }
internal data class PatchSourceAssessment(
    val changed: Set<String> = emptySet(),
    val unknown: Set<String> = emptySet(),
    /** App-scoped source checks with a definitive positive or negative outcome. */
    val checked: Set<String> = emptySet(),
)

/** Stable identity survives renaming; legacy name-only IDs require a unique match. */
internal fun matchHistoricalSourceId(
    snapshot: PatchedAppRecord.PatchedSourceSnapshot,
    available: List<Pair<String, String>>,
): String? {
    available.firstOrNull { it.first == snapshot.sourceId }?.let { return it.first }
    if (snapshot.sourceId.isBlank() || snapshot.sourceId == snapshot.sourceName) {
        return available.filter { it.second.equals(snapshot.sourceName, ignoreCase = true) }
            .singleOrNull()?.first
    }
    return null
}

/** Package-only membership is diagnostics, not proof of an applicable APK build. */
internal fun sourceContainsCompatiblePackage(patches: List<PatchMetadata>?, packageName: String): Boolean =
    patches?.any { patch -> patch.compatiblePackages.any { it.name == packageName } } == true

/** Exclude sources that had an explicitly empty patch selection at patch time. */
internal fun recordedPatchSourcesInUse(
    record: PatchedAppRecord,
): List<PatchedAppRecord.PatchedSourceSnapshot> = record.sourcesSnapshot.filter { snap ->
    val ids = record.patchSelectionByBundle[snap.sourceName]
    ids == null || ids.isNotEmpty()
}

/** Fail closed on missing source, wrong version or missing restricted build code. */
internal fun sourceContainsCompatibleRecordedBuild(
    patches: List<PatchMetadata>?,
    record: PatchedAppRecord,
): Boolean {
    val version = record.apkVersion.removePrefix("v").trim()
    if (version.isBlank() || version.equals("unknown", ignoreCase = true)) return false
    return patches?.any { patch ->
        patch.isCompatibleWith(
            packageName = record.packageName,
            versionName = version,
            versionCode = record.apkVersionCode?.toLong(),
        )
    } == true
}

/** Never mistake an unverified changelog or source for a confirmed zero updates. */
internal fun assessScopedSourceChange(
    used: String,
    latest: String?,
    changelog: List<ChangelogEntry>?,
    appNames: Collection<String>,
    unavailable: Boolean = false,
): ScopedSourceChange {
    if (unavailable || latest.isNullOrBlank() || latest.equals("unknown", true) ||
        used.isBlank() || used.equals("unknown", true)) return ScopedSourceChange.UNKNOWN
    if (!isNewerVersion(latest, used)) return ScopedSourceChange.NO_CHANGE
    if (changelog == null || appNames.isEmpty()) return ScopedSourceChange.UNKNOWN
    return if (ChangelogParser.hasChangesFor(changelog, used, appNames, latest))
        ScopedSourceChange.CHANGED else ScopedSourceChange.NO_CHANGE
}

/** Update guidance for a patched app comparing against resolved patch sources and app versions. */
data class RecallUpdateInfo(
    val sources: List<SourceUpdate>,
    val appUsedVersion: String,
    val appChannel: AppChannel,
    /** Latest version in [appChannel], or null if unknown. */
    val appSuggestedVersion: String?,
    val appOutdated: Boolean,
    /** Whether the patched app version is still supported by the evaluated patch. */
    val appUsedSupported: Boolean = true,
    /** Latest stable app version the evaluated patch supports, if any. */
    val latestStableVersion: String? = null,
    /** Whether a newer stable version exists than what was patched. */
    val stableUpdateAvailable: Boolean = false,
    val metadataResolution: UpdateMetadataResolution = UpdateMetadataResolution.READY,
) {
    /** Preserve separate app and patch knowledge; unknown inputs never mean up-to-date. */
    fun classification(installedVersion: String?, installedPatchUpdateAvailable: Boolean? = null): AppUpdateClassification {
        // A newer repository release is not evidence that this application's patches changed.
        // Prefer positive scoped proof even when another source is temporarily unavailable.
        // Only a complete negative assessment may become "no patch update".
        val patchFact: Boolean? = when (verifiedAppUpdates(this).patch) {
            VerifiedUpdateFact.AVAILABLE -> true
            VerifiedUpdateFact.CURRENT -> false
            VerifiedUpdateFact.UNCHECKED -> null
        }
        val liveVersion = installedVersion?.takeUnless { it.isBlank() || it.equals("unknown", ignoreCase = true) }
        return classifyAppUpdate(
            patchUpdateAvailable = if (liveVersion != null) installedPatchUpdateAvailable else patchFact,
            currentVersion = liveVersion,
            recordVersion = appUsedVersion,
            supportedVersion = appSuggestedVersion,
            metadataResolution = metadataResolution,
        )
    }

    data class SourceUpdate(
        val name: String,
        /** Version recorded when this app was patched. */
        val usedVersion: String,
        val resolvedVersion: String?,
        /** Newest available version. */
        val latestAvailableVersion: String?,
        /** True if [latestAvailableVersion] is newer than [usedVersion]. */
        val outdated: Boolean,
        val hasRelevantChanges: Boolean = false,
        /** Existing private source ID. Display name is never a reliable identity. */
        val sourceId: String = name,
        /** Offline, missing release info or changelog; never a confirmed no-update. */
        val checkIncomplete: Boolean = false,
        /** Verified release channel, not inferred from a display name. */
        val channel: HomePatchBundleChannel = HomePatchBundleChannel.UNKNOWN,
        /** True only after a definitive check for this app/source. */
        val metadataKnown: Boolean = false,
        /** Read-only reason; independent of update badges and signing/install permissions. */
        val sourceIssue: HistoricalSourceIssue? = null,
    )

    val patchesChanged: Boolean get() = sources.any { it.hasRelevantChanges }
    val patchCheckIncomplete: Boolean get() = sources.isEmpty() || sources.any { it.checkIncomplete }

    enum class AppChannel { STABLE, EXPERIMENTAL, UNKNOWN }
}

/** Device status for a patched app reported by ADB. */
data class DeviceAppInfo(
    val installed: Boolean,
    val installedVersion: String?,
    /** True if the installed package signature matches Morphe keystores, or null if undetermined. */
    val signedByMorphe: Boolean? = null,
    /** True if an output APK is available that is newer than what is currently installed. */
    val installPending: Boolean = false,
    /** Positive only when on-device SHA-256 matches the recorded and rehashed output APK. */
    val exactBuildVerified: Boolean? = null,
    /** Observed update owner, NOT a guarantee that Play will hide an update. */
    val updateOwnerPackage: String? = null,
    /** True when dumpsys for the exact installed package was successfully parsed. */
    val updateOwnerChecked: Boolean = false,
    /** Android package versionCode, read from this exact device/package. */
    val androidVersionCode: Long? = null,
)

/** Top-level home screen pages navigated via the central navigation pill. */
enum class HomePage { SOURCES, APPS }

data class HomeUiState(
    val selectedPage: HomePage = HomePage.APPS,
    val selectedApk: File? = null,
    val apkInfo: ApkInfo? = null,
    val error: String? = null,
    val isDragHovering: Boolean = false,
    val isReady: Boolean = false,
    val isAnalyzing: Boolean = false,
    val isLoadingPatches: Boolean = true,
    val isOffline: Boolean = false,
    val isDefaultSource: Boolean = true,
    val supportedApps: List<SupportedApp> = emptyList(),
    /** Per-package recall state for home-screen badges. */
    val patchedStates: Map<String, PatchedAppState> = emptyMap(),
    val patchedRecords: List<PatchedAppRecord> = emptyList(),
    /** Per-package update info (patch-file + app freshness) for the list/cards. */
    val updateInfoByPackage: Map<String, RecallUpdateInfo> = emptyMap(),
    val appListFilter: AppListFilter = AppListFilter.ALL,
    val sortMode: HomeAppSortMode = HomeAppSortMode.RECOMMENDED,
    /** Package currently being installed to the device. */
    val installingPackage: String? = null,
    /** Package currently being uninstalled from the device. */
    val uninstallingPackage: String? = null,
    /** Historic patched-app details, keyed by original package name. */
    val deviceAppInfo: Map<String, DeviceAppInfo> = emptyMap(),
    /** Actual Android package identity for each installed stock / renamed package. */
    val deviceInstalledAppInfo: Map<String, DeviceAppInfo> = emptyMap(),
    /** All package identifiers reported by the exact selected, ready ADB endpoint. */
    val deviceInstalledPackages: Set<String> = emptySet(),
    /** Human-readable labels verified against the current installed device identity. */
    val deviceAppLabels: Map<String, String> = emptyMap(),
    val deviceLabelIndexState: AppLabelIndexState = AppLabelIndexState.NOT_STARTED,
    val deviceLabelIndexedCount: Int = 0,
    /** Null while disconnected, switching targets, or when the read has failed. */
    val deviceInventorySerial: String? = null,
    /** Serial-bound asynchronous refresh state. Old snapshots are cleared while loading. */
    val deviceRefreshSerial: String? = null,
    val deviceRefreshStage: DeviceInventoryRefreshStage = DeviceInventoryRefreshStage.IDLE,
    val patchesVersion: String? = null,
    val patchesChannel: PatchResolver.Channel? = null,
    val patchSourceName: String? = null,
    val patchLoadError: String? = null,
    /** Read-only source resolution progress; not patch/app update proof. */
    val sourceUpdateBanner: SourceUpdateBannerState = SourceUpdateBannerState(),
    val updateInfo: UpdateInfo? = null,
    /** Custom DESKTOP distribution update check; patch-source checks are separate. */
    val updateCheckStatus: AppUpdateCheck? = null,
    val updateCheckFailureDismissed: Boolean = false,
    val dismissedUpdateVersion: String? = null,
    val updateBannerSessionDismissed: Boolean = false,
    /** True if the multi-source intro hint should be displayed. */
    val showMultiSourceHint: Boolean = false,
    /** True if at least one patch source failed to load while others succeeded. */
    val showSourcesFailedBanner: Boolean = false,
    /** Count of sources that failed to load. */
    val failedSourcesCount: Int = 0,
    /** All failures are verified older-major Patcher bundles, not network/signer errors. */
    val onlyLegacySourcesFailed: Boolean = false,
    /** Source IDs that failed to load. */
    val failedSourceIds: Set<String> = emptySet(),
    /** Preferred patch source name per app package name for Simple mode. */
    val preferredPatchSourceByPackage: Map<String, String> = emptyMap(),
) {
    /** True if an update is available and has not been dismissed for the session or version. */
    val showUpdateBanner: Boolean
        get() = updateInfo != null &&
                updateInfo.latestVersion != dismissedUpdateVersion &&
                !updateBannerSessionDismissed

    /** Failed or untrusted checks are explicitly unknown, never "up to date". */
    val showCustomUpdateCheckFailure: Boolean
        get() = updateCheckStatus == AppUpdateCheck.Failed && !updateCheckFailureDismissed
}

data class ApkInfo(
    val fileName: String,
    val filePath: String,
    val fileSize: Long,
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Int? = null,
    val architectures: List<String> = emptyList(),
    val minSdk: Int? = null,
    val suggestedVersion: String? = null,
    val versionStatus: VersionStatus = VersionStatus.UNKNOWN,
    val requiredBuildCodes: Set<Int> = emptySet(),
    val checksumStatus: ChecksumStatus = ChecksumStatus.NotConfigured,
    val isUnsupportedApp: Boolean = false,
    /** True if manifest parsing fell back to heuristics, producing approximate details. */
    val hasLimitedInfo: Boolean = false,
)

data class ApkValidationResult(
    val isValid: Boolean,
    val apkInfo: ApkInfo? = null,
    val errorMessage: String? = null,
    val errorRes: StringResource? = null,
    val errorArgs: List<Any> = emptyList(),
) {
    suspend fun getUserErrorMessage(): String? {
        val res = errorRes ?: return errorMessage
        return getString(res, *errorArgs.toTypedArray())
    }
}

private data class AppCatalogData(
    val supportedApps: List<SupportedApp>,
    val patchedStates: Map<String, PatchedAppState>,
    val patchedRecords: List<PatchedAppRecord>,
    val updateInfoByPackage: Map<String, RecallUpdateInfo>,
)
