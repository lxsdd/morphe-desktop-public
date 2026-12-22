/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.ui.screens.home

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.currentBackStackEntryAsState
import app.morphe.engine.OriginalApkStore
import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.model.VersionResolution
import app.morphe.engine.model.VersionStatus
import app.morphe.engine.patches.SupportedAppCatalog
import app.morphe.engine.patches.additionalPublishedReleases
import app.morphe.engine.patches.isComparablePublishedReleaseTag
import app.morphe.engine.patches.resolveVersionStatus
import app.morphe.engine.util.AdbException
import app.morphe.gui.LocalModeState
import app.morphe.gui.LocalNavController
import app.morphe.gui.PatchSelectionParams
import app.morphe.gui.PatchSelectionScreenRoute
import app.morphe.gui.PatchesScreenRoute
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.PatchingScreenRoute
import app.morphe.gui.data.repository.PatchSourceManager
import app.morphe.gui.navigateComplex
import app.morphe.gui.ui.components.AddPatchSourceDialog
import app.morphe.gui.ui.components.ChangelogDialog
import app.morphe.gui.ui.components.DeviceInstallConfirmationDialog
import app.morphe.gui.ui.components.MorpheErrorBar
import app.morphe.gui.ui.components.SourceManagementSheet
import app.morphe.gui.ui.components.SourceOnlineAudit
import app.morphe.gui.ui.components.mayAuditPublishedSource
import app.morphe.gui.ui.components.sameSourceAuditIdentity
import app.morphe.gui.ui.components.SourcesPage
import app.morphe.gui.ui.screens.home.components.ForgetConfirmDialog
import app.morphe.gui.ui.screens.home.components.FullScreenDropZone
import app.morphe.gui.ui.screens.home.components.HeaderBar
import app.morphe.gui.ui.screens.home.components.HomeBanners
import app.morphe.gui.ui.screens.home.DeviceInventoryRefreshStage
import app.morphe.gui.ui.screens.home.components.AppListFilter
import app.morphe.gui.ui.screens.home.components.HomeSplitLayout
import app.morphe.gui.ui.screens.home.components.DirectExistingApkInstallFlow
import app.morphe.gui.ui.screens.home.components.DeviceAppDetailsDialog
import app.morphe.gui.ui.screens.home.components.resolveDeviceInventoryDisplayName
import app.morphe.gui.ui.screens.home.components.resolvePatchedHistoryDisplayName
import app.morphe.gui.ui.screens.home.components.DevicePatchSourceDetails
import app.morphe.gui.ui.screens.home.components.availableDevicePatches
import app.morphe.gui.ui.screens.home.components.installedSeparateHistoryPackage
import app.morphe.gui.ui.screens.home.components.PatchedAppDetailDialog
import app.morphe.gui.ui.screens.home.components.UninstallConfirmDialog
import app.morphe.gui.ui.screens.home.components.VersionWarningDialog
import app.morphe.gui.ui.screens.home.components.handleContinue
import app.morphe.gui.ui.screens.home.components.openFilePicker
import app.morphe.gui.util.DeviceInstallConfirmationGate
import app.morphe.gui.util.DeviceInstallConfirmationRequest
import app.morphe.gui.util.DeviceMonitor
import app.morphe.gui.util.captureOperationTarget
import app.morphe.gui.util.PatchException
import app.morphe.gui.util.getUserMessage
import app.morphe.gui.util.humanizePatchLoadError
import app.morphe.gui.util.sourceChannelMap
import app.morphe.gui.util.sourceErrorMap
import app.morphe.gui.util.sourceSignerChangedMap
import app.morphe.gui.util.sourceSigningKeyFingerprintMap
import app.morphe.gui.util.sourceSigningKeyMap
import app.morphe.gui.util.sourceUpdateMap
import app.morphe.gui.util.sourceAdditionalReleaseMap
import app.morphe.gui.util.sourceVersionMap
import app.morphe.gui.ui.screens.home.components.proceedToPatching
import app.morphe.gui.ui.theme.Defaults
import app.morphe.gui.util.LocalPatchSourceHeader
import java.awt.Desktop
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

private data class PendingHistoryInstall(
    val recordPackageName: String,
    val confirmation: DeviceInstallConfirmationRequest,
)

@Composable
fun HomeScreen(
    viewModel: HomeViewModel = koinViewModel()
) {
    CompositionLocalProvider(LocalPatchSourceHeader provides viewModel::patchSourceHeadersFor) {
        HomeScreenContent(viewModel = viewModel)
    }
}

@Composable
fun HomeScreenContent(
    viewModel: HomeViewModel
) {
    val navController = LocalNavController.current
    val modeState = LocalModeState.current
    val isSimple = modeState.isSimple
    val uiState by viewModel.uiState.collectAsState()
    val monitoredDevices by DeviceMonitor.state.collectAsState()
    val selectedSerial = monitoredDevices.captureOperationTarget()?.serial
    // Synchronously mask the previous serial's data before the ViewModel's ADB
    // collector has completed its asynchronous refresh for the new selection.
    val visibleDeviceUiState = if (selectedSerial != null &&
        (uiState.deviceInventorySerial == selectedSerial ||
            uiState.deviceRefreshSerial == selectedSerial)) uiState
        else uiState.copy(
            deviceAppInfo = emptyMap(), deviceInstalledAppInfo = emptyMap(),
            deviceInstalledPackages = emptySet(), deviceAppLabels = emptyMap(),
            deviceLabelIndexState = app.morphe.gui.util.AppLabelIndexState.NOT_STARTED,
            deviceLabelIndexedCount = 0,
            deviceInventorySerial = null, deviceRefreshSerial = null,
            deviceRefreshStage = DeviceInventoryRefreshStage.IDLE,
        )

    // Poll device installation state on initial load.
    LaunchedEffect(Unit) { viewModel.refreshDeviceInfo() }

    val coroutineScope = rememberCoroutineScope()
    val patchSourceManager: PatchSourceManager = koinInject()
    val allSources by patchSourceManager.allSources.collectAsState()

    // The per-source action performs only a fresh published-release listing. It never
    // downloads a bundle or changes signer trust, patch selection, APKs or devices.
    // Keep an identity snapshot alongside each result so stale async responses from
    // a renamed/replaced source never appear as another source's release evidence.
    val sourceOnlineAudits = remember {
        mutableStateMapOf<String, Pair<PatchSource, SourceOnlineAudit>>()
    }
    val visibleSourceAudits = sourceOnlineAudits.mapNotNull { (id, item) ->
        val live = allSources.firstOrNull { it.id == id }
        if (sameSourceAuditIdentity(item.first, live)) id to item.second else null
    }.toMap()
    val onAuditSource: (String) -> Unit = { sourceId ->
        val source = patchSourceManager.allSources.value.firstOrNull {
            it.id == sourceId && mayAuditPublishedSource(it)
        }
        val previousAudit = sourceOnlineAudits[sourceId]
        if (source != null && (previousAudit == null ||
            !sameSourceAuditIdentity(previousAudit.first, source) ||
            previousAudit.second != SourceOnlineAudit.Checking)
        ) {
            sourceOnlineAudits[sourceId] = source to SourceOnlineAudit.Checking
            coroutineScope.launch {
                val repo = patchSourceManager.getRepositoryForSource(source)
                val response = try {
                    withContext(Dispatchers.IO) { repo?.auditPublishedReleases() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val live = patchSourceManager.allSources.value.firstOrNull { it.id == sourceId }
                if (sourceOnlineAudits[sourceId]?.first != source) return@launch
                if (!sameSourceAuditIdentity(source, live)) {
                    sourceOnlineAudits.remove(sourceId)
                    return@launch
                }
                val published = response?.getOrNull()
                val status = if (published == null) {
                    SourceOnlineAudit.Failed
                } else {
                    val loadedVersion = viewModel.getResolvedSourcesSnapshot()
                        ?.usableResolvedSources
                        ?.firstOrNull { it.source.id == sourceId }
                        ?.resolvedVersion
                    SourceOnlineAudit.Checked(
                        alternatives = additionalPublishedReleases(loadedVersion, published),
                        comparableToLoadedVersion = isComparablePublishedReleaseTag(loadedVersion),
                    )
                }
                sourceOnlineAudits[sourceId] = source to status
            }
        }
    }

    val pagerState = rememberPagerState(initialPage = uiState.selectedPage.ordinal) { HomePage.entries.size }
    val openPage: (HomePage) -> Unit = { page ->
        viewModel.selectPage(page)
        coroutineScope.launch { pagerState.animateScrollToPage(page.ordinal) }
    }
    LaunchedEffect(pagerState.currentPage) {
        viewModel.selectPage(HomePage.entries[pagerState.currentPage])
    }
    LaunchedEffect(uiState.selectedPage) {
        if (pagerState.currentPage != uiState.selectedPage.ordinal) {
            pagerState.animateScrollToPage(uiState.selectedPage.ordinal)
        }
    }

    var showDirectApkInstall by remember { mutableStateOf(false) }
    if (showDirectApkInstall) {
        DirectExistingApkInstallFlow(
            onDismiss = { showDirectApkInstall = false },
            onInstalled = { viewModel.refreshDeviceInfo() },
        )
    }

    var showChangelogDialog by remember { mutableStateOf(false) }
    if (showChangelogDialog) ChangelogDialog(onDismiss = { showChangelogDialog = false })
    var showSourceManagementSheet by rememberSaveable { mutableStateOf(false) }
    var pendingReopenSheet by rememberSaveable { mutableStateOf(false) }

    // Navigates to patch selection using resolved patch bundles.
    fun launchPatch(
        record: PatchedAppRecord,
        apkPath: String,
        patchFilePaths: List<String>,
        sourceNames: List<String>,
        selectedApkVersion: String,
    ) {
        if (patchFilePaths.isEmpty()) return
        navController.navigateComplex(
            PatchSelectionScreenRoute,
            PatchSelectionParams(
                apkPath = apkPath,
                apkName = resolvePatchedHistoryDisplayName(record, uiState.supportedApps),
                patchesFilePath = patchFilePaths.first(),
                packageName = record.packageName,
                patchesFilePaths = patchFilePaths,
                patchSourceNames = sourceNames,
                initialSelectionByBundle = record.patchSelectionByBundle,
                initialPatchOptions = record.patchOptionValues,
                apkVersion = selectedApkVersion,
            )
        )
    }

    var forgetConfirm by remember { mutableStateOf<PatchedAppRecord?>(null) }
    var forgetDeleteOriginal by remember { mutableStateOf(false) }
    val onForget: (String) -> Unit = { pkg ->
        forgetDeleteOriginal = false
        forgetConfirm = viewModel.getPatchedRecord(pkg)
    }
    forgetConfirm?.let { record ->
        ForgetConfirmDialog(
            record = record,
            hasKeptOriginal = OriginalApkStore.shared.keptOriginalOf(record) != null,
            deleteOriginal = forgetDeleteOriginal,
            onDeleteOriginalChange = { forgetDeleteOriginal = it },
            onDismiss = { forgetConfirm = null },
            onConfirm = {
                viewModel.forgetPatchedApp(
                    record.packageName,
                    deleteOriginal = forgetDeleteOriginal,
                    expectedOriginalPath = record.inputApkPath,
                )
                forgetConfirm = null
            },
        )
    }

    var historyInstallConfirm by remember { mutableStateOf<PendingHistoryInstall?>(null) }
    var preparingHistoryInstall by remember { mutableStateOf(false) }

    fun requestHistoryInstall(packageName: String) {
        if (preparingHistoryInstall || historyInstallConfirm != null ||
            uiState.installingPackage != null) return
        val saved = viewModel.getPatchedRecord(packageName) ?: return
        val selected = DeviceMonitor.state.value.captureOperationTarget()
        if (selected == null) {
            viewModel.showError("Select a ready Android device before confirming installation.")
            return
        }
        preparingHistoryInstall = true
        coroutineScope.launch {
            try {
                val request = withContext(Dispatchers.IO) {
                    DeviceInstallConfirmationGate.prepare(File(saved.outputApkPath), selected)
                }
                val stillSelected = DeviceMonitor.state.value.captureOperationTarget()?.serial == selected.serial
                val current = viewModel.getPatchedRecord(packageName)
                if (!stillSelected || current == null) {
                    viewModel.showError("Device or history entry changed; installation cancelled.")
                } else {
                    request.fold(
                        onSuccess = { approval ->
                            if (approval.packageName != current.installedPackageName ||
                                !DeviceInstallConfirmationGate.matchesHistoryOutput(
                                    approval, current.outputApkPath,
                                    current.outputApkSha256, current.apkVersion
                                )
                            ) {
                                viewModel.showError(
                                    "APK differs from the recorded patched output. Repatch or relink it first."
                                )
                            } else {
                                historyInstallConfirm = PendingHistoryInstall(packageName, approval)
                            }
                        },
                        onFailure = { err ->
                            viewModel.showError(err.message ?: "Could not verify the output APK.")
                        },
                    )
                }
            } finally {
                preparingHistoryInstall = false
            }
        }
    }

    historyInstallConfirm?.let { pending ->
        DeviceInstallConfirmationDialog(
            request = pending.confirmation,
            stillSelectedAndReady =
                monitoredDevices.captureOperationTarget()?.serial == pending.confirmation.target.serial &&
                !preparingHistoryInstall,
            previouslyInstalled = pending.confirmation.packageName in
                visibleDeviceUiState.deviceInstalledPackages,
            onDismiss = { historyInstallConfirm = null },
            onConfirm = {
                historyInstallConfirm = null
                viewModel.installPatchedApp(pending.recordPackageName, pending.confirmation)
            },
        )
    }

    var uninstallConfirm by remember { mutableStateOf<PatchedAppRecord?>(null) }
    var uninstallAlsoForget by remember { mutableStateOf(false) }
    var uninstallDeleteOriginal by remember { mutableStateOf(false) }
    val onUninstall: (String) -> Unit = { pkg ->
        uninstallAlsoForget = false
        uninstallDeleteOriginal = false
        uninstallConfirm = viewModel.getPatchedRecord(pkg)
    }
    uninstallConfirm?.let { record ->
        UninstallConfirmDialog(
            record = record,
            alsoForget = uninstallAlsoForget,
            onAlsoForgetChange = {
                uninstallAlsoForget = it
                if (!it) uninstallDeleteOriginal = false
            },
            hasKeptOriginal = OriginalApkStore.shared.keptOriginalOf(record) != null,
            deleteOriginal = uninstallDeleteOriginal,
            onDeleteOriginalChange = { uninstallDeleteOriginal = it },
            onDismiss = { uninstallConfirm = null },
            onConfirm = {
                viewModel.uninstallPatchedApp(
                    record.packageName,
                    alsoForget = uninstallAlsoForget,
                    deleteOriginal = uninstallAlsoForget && uninstallDeleteOriginal,
                    expectedOriginalPath = record.inputApkPath,
                )
                uninstallConfirm = null
            },
        )
    }

    var detailRecord by remember { mutableStateOf<PatchedAppRecord?>(null) }
    var detailOriginSerial by remember { mutableStateOf<String?>(null) }
    var untrackedDevicePackage by remember { mutableStateOf<String?>(null) }
    var untrackedOriginSerial by remember { mutableStateOf<String?>(null) }
    val onShowDetail: (PatchedAppRecord) -> Unit = { record ->
        detailOriginSerial = selectedSerial.takeIf { uiState.appListFilter == AppListFilter.DEVICE }
        detailRecord = record
    }
    val onShowDeviceApp: (String) -> Unit = { pkg ->
        untrackedOriginSerial = selectedSerial
        untrackedDevicePackage = pkg
    }
    LaunchedEffect(selectedSerial) {
        if (historyInstallConfirm?.confirmation?.target?.serial != selectedSerial) {
            historyInstallConfirm = null
        }
        if (detailOriginSerial != null && detailOriginSerial != selectedSerial) detailRecord = null
        if (untrackedOriginSerial != selectedSerial) untrackedDevicePackage = null
    }

    untrackedDevicePackage?.let { pkg ->
        val installed = selectedSerial != null && untrackedOriginSerial == selectedSerial &&
            visibleDeviceUiState.deviceInventorySerial == selectedSerial &&
            pkg in visibleDeviceUiState.deviceInstalledPackages
        if (!installed) {
            // A switched/disconnected device must never display stale package details.
            untrackedDevicePackage = null
        } else {
            val version = visibleDeviceUiState.deviceInstalledAppInfo[pkg]?.installedVersion
            val snapshot = viewModel.getResolvedSourcesSnapshot()
            val byId = snapshot?.resolved.orEmpty().associateBy { it.source.id }
            val sources = snapshot?.patchesBySource.orEmpty().mapNotNull { (id, patches) ->
                val available = availableDevicePatches(patches, pkg, version)
                if (available.isEmpty()) null else DevicePatchSourceDetails(
                    sourceName = byId[id]?.source?.name
                        ?: allSources.firstOrNull { it.id == id }?.name ?: id,
                    sourceVersion = byId[id]?.resolvedVersion,
                    patches = available,
                )
            }.sortedBy { it.sourceName.lowercase() }
            DeviceAppDetailsDialog(
                packageName = pkg,
                app = uiState.supportedApps.firstOrNull { it.packageName == pkg },
                deviceInfo = visibleDeviceUiState.deviceInstalledAppInfo[pkg],
                patchSources = sources,
                separateLocalPackage = installedSeparateHistoryPackage(
                    pkg, visibleDeviceUiState.deviceInstalledPackages, visibleDeviceUiState.patchedRecords),
                resolvedDisplayName = visibleDeviceUiState.deviceAppLabels[pkg],
                onDismiss = { untrackedDevicePackage = null },
            )
        }
    }
    var bundleVersionsBySource by remember { mutableStateOf(emptyMap<String, List<BundleRelease>>()) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var preparingPatch by remember { mutableStateOf(false) }
    var patchPrepProgress by remember { mutableStateOf<Pair<String, Float>?>(null) }
    val activeSources = viewModel.activePatchSources()
    val detailRecordSources = detailRecord?.let { viewModel.activePatchSourcesFor(it) } ?: activeSources
    val detailCompatibleSources = detailRecord?.let { viewModel.compatiblePatchSourcesFor(it.packageName) } ?: emptyList()
    val allDetailSources = (detailRecordSources + detailCompatibleSources).distinctBy { it.name }
    LaunchedEffect(detailRecord?.packageName, allDetailSources.map { it.name }) {
        if (detailRecord == null) return@LaunchedEffect
        bundleVersionsBySource = allDetailSources.associate { src ->
            src.name to viewModel.availableBundleVersions(src.name)
        }
    }
    if (showAddSourceDialog) {
        AddPatchSourceDialog(
            onDismiss = { showAddSourceDialog = false },
            onAdd = { source ->
                showAddSourceDialog = false
                coroutineScope.launch {
                    patchSourceManager.addSource(source)
                    viewModel.retryLoadPatches()
                }
            },
        )
    }
    detailRecord?.takeIf { detailOriginSerial == null || detailOriginSerial == selectedSerial }?.let { record ->
        val updateInfo = uiState.updateInfoByPackage[record.packageName] ?: viewModel.recallUpdateInfo(record)
        PatchedAppDetailDialog(
            record = record,
            state = uiState.patchedStates[record.packageName] ?: PatchedAppState.PATCHED,
            deviceInfo = visibleDeviceUiState.deviceAppInfo[record.packageName],
            updateInfo = updateInfo,
            supportedApp = uiState.supportedApps.find { it.packageName == record.packageName },
            resolvedDisplayName = if (detailOriginSerial != null && detailOriginSerial == selectedSerial) {
                resolveDeviceInventoryDisplayName(
                    installedPackageName = record.installedPackageName,
                    recordedDisplayName = record.displayName,
                    originalPackageName = record.packageName,
                    originalCatalogName = uiState.supportedApps.firstOrNull {
                        it.packageName == record.packageName
                    }?.displayName,
                    installedCatalogName = uiState.supportedApps.firstOrNull {
                        it.packageName == record.installedPackageName
                    }?.displayName,
                    androidResolvedName = visibleDeviceUiState.deviceAppLabels[record.installedPackageName],
                )
            } else resolvePatchedHistoryDisplayName(record, uiState.supportedApps),
            activeSources = detailRecordSources,
            compatibleSources = detailCompatibleSources,
            allSources = allSources,
            bundleVersionsBySource = bundleVersionsBySource,
            isSimple = isSimple,
            onSetSourceEnabled = { id, enabled ->
                coroutineScope.launch {
                    patchSourceManager.setSourceEnabled(id, enabled)
                    viewModel.retryLoadPatches()
                }
            },
            onAddSource = { showAddSourceDialog = true },
            onAddLocalBundle = { path ->
                coroutineScope.launch {
                    patchSourceManager.addSource(
                        PatchSource(
                            id = UUID.randomUUID().toString(),
                            name = File(path).nameWithoutExtension,
                            type = PatchSourceType.LOCAL,
                            filePath = path,
                        )
                    )
                    viewModel.retryLoadPatches()
                }
            },
            onResolveApkVersion = { path -> viewModel.apkVersionOf(path) },
            onIsBundleCached = { name, tag -> viewModel.isBundleCached(name, tag) },
            onSupportedAppFor = { pkg, overrides -> viewModel.supportedAppFor(pkg, overrides) },
            onDownloadBundle = { name, tag, onProgress -> viewModel.downloadBundle(name, tag, onProgress) },
            onDismiss = { detailRecord = null },
            preparingPatch = preparingPatch,
            patchPrepProgress = patchPrepProgress,
            onPatchWith = { apkPath, overrides, chosenSource ->
                coroutineScope.launch {
                    preparingPatch = true
                    patchPrepProgress = null
                    try {
                        // Reject a mismatched or unreadable newly selected APK before navigating.
                        // Never reuse the old history record's appVersion for a new input file.
                        val selectedApkVersion = viewModel.inspectRepatchInput(record, apkPath)
                        viewModel.resolvePatchFilesFor(record, overrides, chosenSource) { name, pct ->
                            patchPrepProgress = name to pct
                        }
                            .onSuccess { (files, names) ->
                                detailRecord = null
                                if (isSimple) {
                                    val config = viewModel.createSimpleRepatchConfig(record, apkPath, files.map { File(it) }, chosenSource)
                                    navController.navigateComplex(PatchingScreenRoute, config)
                                } else {
                                    launchPatch(record, apkPath, files, names, selectedApkVersion)
                                }
                            }
                            .onFailure {
                                val userMsg = (it as? PatchException)?.getUserMessage()
                                    ?: (it as? AdbException)?.getUserMessage()
                                    ?: humanizePatchLoadError(it)
                                viewModel.showError(userMsg)
                            }
                    } catch (e: IllegalArgumentException) {
                        viewModel.showError(e.message ?: "The selected APK cannot be patched.")
                    } finally {
                        preparingPatch = false
                        patchPrepProgress = null
                    }
                }
            },
            onForget = { onForget(record.packageName) },
            onOpenFolder = {
                coroutineScope.launch(Dispatchers.IO) {
                    runCatching {
                        val parent = File(record.outputApkPath).parentFile
                        if (parent != null && parent.exists()) Desktop.getDesktop().open(parent)
                    }
                }
            },
            onRelinkApk = { path ->
                viewModel.relinkPatchedApk(record.packageName, path) { updated ->
                    detailRecord = updated
                }
            },
            onInstall = { requestHistoryInstall(record.packageName) },
            onUninstall = { onUninstall(record.packageName) },
            installing = uiState.installingPackage == record.packageName,
            uninstalling = uiState.uninstallingPackage == record.packageName,
        )
    }

    // Delay sheet re-opening until transition completes to prevent visual flashing.
    LaunchedEffect(Unit) {
        if (pendingReopenSheet) {
            delay(220.milliseconds)
            showSourceManagementSheet = true
            pendingReopenSheet = false
        }
    }

    val currentEntry by navController.currentBackStackEntryAsState()
    LaunchedEffect(currentEntry) {
        viewModel.refreshPatchesIfNeeded()
    }

    if (showSourceManagementSheet) {
        val snapshot = viewModel.getResolvedSourcesSnapshot()
        SourceManagementSheet(
            sources = allSources,
            sourceVersions = snapshot.sourceVersionMap(),
            sourceChannels = snapshot.sourceChannelMap(),
            sourceUpdates = snapshot.sourceUpdateMap(),
            sourceAdditionalReleases = snapshot.sourceAdditionalReleaseMap(),
            onAuditSource = onAuditSource,
            sourceAudits = visibleSourceAudits,
            sourceErrors = snapshot.sourceErrorMap(),
            sourceSigningKeyFingerprints = snapshot.sourceSigningKeyFingerprintMap(),
            sourceSigningKeys = snapshot.sourceSigningKeyMap(),
            sourceSignerChanged = snapshot.sourceSignerChangedMap(),
            onTrustSigningKey = { sourceId, newKey ->
                coroutineScope.launch {
                    patchSourceManager.trustNewSigningKey(sourceId, newKey)
                    viewModel.retryLoadPatches()
                }
            },
            isLoading = uiState.isLoadingPatches,
            onToggleEnabled = { id, enabled ->
                coroutineScope.launch {
                    patchSourceManager.setSourceEnabled(id, enabled)
                    // Reload patches to update available apps and version badges.
                    viewModel.retryLoadPatches()
                }
            },
            onAdd = { source ->
                coroutineScope.launch { patchSourceManager.addSource(source) }
            },
            onEdit = { updated ->
                coroutineScope.launch {
                    patchSourceManager.updateSource(updated)
                    viewModel.retryLoadPatches(forceRefresh = true)
                }
            },
            onRemove = { id ->
                coroutineScope.launch { patchSourceManager.removeSource(id) }
            },
            onReorder = { orderedIds ->
                coroutineScope.launch {
                    patchSourceManager.reorderSources(orderedIds)
                    // Reload patches to reflect updated source priority.
                    viewModel.retryLoadPatches()
                }
            },
            onOpenPatches = if (isSimple) null else { sourceId ->
                // Hide sheet during transition and schedule reopen upon return.
                showSourceManagementSheet = false
                pendingReopenSheet = true
                coroutineScope.launch {
                    patchSourceManager.switchSource(sourceId)
                    navController.navigate(PatchesScreenRoute(
                        apkName = uiState.apkInfo?.appName ?: ""
                    ))
                }
            },
            onDismiss = { showSourceManagementSheet = false },
            onRefresh = { viewModel.retryLoadPatches(forceRefresh = true) },
            enabled = !uiState.isAnalyzing,
        )
    }

    FullScreenDropZone(
        onDragHoverChange = { viewModel.setDragHover(it) },
        onFilesDropped = { viewModel.onFilesDropped(it) },
        enabled = !uiState.isAnalyzing
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
        ) {
            val padding = 24.dp

            val resolvedSnapshot = viewModel.getResolvedSourcesSnapshot()
            // Patch sources providing patches for the selected APK.
            val patchSourcesForSelectedApk: List<String> = uiState.apkInfo?.let { info ->
                val snapshot = resolvedSnapshot ?: return@let null
                snapshot.patchesBySource.entries
                    .filter { (_, patches) ->
                        patches.any { p -> p.compatiblePackages.any { it.name == info.packageName } }
                    }
                    .mapNotNull { (sourceId, _) ->
                        allSources.firstOrNull { it.id == sourceId }?.name
                    }
            } ?: emptyList()

            var selectedSimplePatchSource by remember(uiState.apkInfo?.packageName) { mutableStateOf<String?>(null) }
            val preferredSource = uiState.apkInfo?.packageName?.let { pkg ->
                uiState.preferredPatchSourceByPackage[pkg]
            }
            val effectiveSimplePatchSource = selectedSimplePatchSource?.takeIf { it in patchSourcesForSelectedApk }
                ?: preferredSource?.let { pref ->
                    patchSourcesForSelectedApk.firstOrNull { it.equals(pref, ignoreCase = true) }
                }
                ?: patchSourcesForSelectedApk.firstOrNull()

            val effectiveApkInfo = remember(uiState.apkInfo, effectiveSimplePatchSource, resolvedSnapshot, isSimple) {
                val apk = uiState.apkInfo ?: return@remember null
                if (!isSimple) return@remember apk
                val sourceName = effectiveSimplePatchSource ?: return@remember apk
                val sourceId = allSources.firstOrNull { it.name.equals(sourceName, ignoreCase = true) }?.id
                    ?: return@remember apk
                val patches = resolvedSnapshot?.patchesBySource?.get(sourceId)
                    ?: return@remember apk
                val relevantPatches = patches.filter { p ->
                    p.compatiblePackages.any { it.name == apk.packageName }
                }
                val app = SupportedAppCatalog.extractSupportedAppsFromMetadata(relevantPatches)
                    .firstOrNull { it.packageName == apk.packageName }
                val resolution = if (app != null) {
                    resolveVersionStatus(apk.versionName, app, apk.versionCode)
                } else {
                    VersionResolution(VersionStatus.UNKNOWN, null)
                }
                apk.copy(
                    versionStatus = resolution.status,
                    suggestedVersion = resolution.suggestedVersion,
                    requiredBuildCodes = resolution.requiredBuildCodes,
                    isUnsupportedApp = app == null,
                )
            }
            val activeApkInfo = effectiveApkInfo ?: uiState.apkInfo

            var showVersionWarningDialog by remember { mutableStateOf(false) }

            if (showVersionWarningDialog && activeApkInfo != null) {
                VersionWarningDialog(
                    versionStatus = activeApkInfo.versionStatus,
                    currentVersion = activeApkInfo.versionName,
                    requiredBuildCodes = activeApkInfo.requiredBuildCodes,
                    currentBuildCode = activeApkInfo.versionCode?.toString(),
                    onConfirm = {
                        showVersionWarningDialog = false
                        proceedToPatching(
                            apkInfo = activeApkInfo,
                            viewModel = viewModel,
                            navController = navController,
                            isSimple = isSimple,
                            selectedPatchSource = effectiveSimplePatchSource,
                            coroutineScope = coroutineScope,
                        )
                    },
                    onDismiss = { showVersionWarningDialog = false }
                )
            }

            val patchesLoaded = !uiState.isLoadingPatches && viewModel.getCachedPatchesFile() != null
            val onRetry: () -> Unit = { viewModel.retryLoadPatches() }
            val onClearClick: () -> Unit = { viewModel.clearSelection() }
            val onChangeClick: () -> Unit = {
                coroutineScope.launch {
                    openFilePicker()?.let { file ->
                        viewModel.onFileSelected(file)
                    }
                }
            }
            val onContinueClick: () -> Unit = {
                handleContinue(
                    uiState = if (activeApkInfo != null) uiState.copy(apkInfo = activeApkInfo) else uiState,
                    viewModel = viewModel,
                    navController = navController,
                    isSimple = isSimple,
                    selectedPatchSource = effectiveSimplePatchSource,
                    coroutineScope = coroutineScope,
                ) {
                    showVersionWarningDialog = true
                }
            }

            // Map of package names to their providing patch sources.
            val sourceNamesByPackage: Map<String, List<String>> = if (resolvedSnapshot == null) {
                emptyMap()
            } else {
                val sourceIdToName = allSources.associate { it.id to it.name }
                val accum = mutableMapOf<String, MutableList<String>>()
                resolvedSnapshot.patchesBySource.forEach { (sourceId, patches) ->
                    val name = sourceIdToName[sourceId] ?: return@forEach
                    val packages = patches.flatMap { it.compatiblePackages.map { p -> p.name } }
                        .filter { it.isNotBlank() }
                        .toSet()
                    packages.forEach { pkg ->
                        accum.getOrPut(pkg) { mutableListOf() }.add(name)
                    }
                }
                accum
            }
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    HeaderBar(
                        uiState = uiState,
                        onRetry = onRetry,
                        onUpdateChannelChanged = { viewModel.refreshUpdateCheck() },
                        selectedPage = HomePage.entries[pagerState.currentPage],
                        onSelectPage = openPage,
                    )

                    key(currentEntry) {
                        var contentVisible by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) {
                            contentVisible = true
                        }

                        AnimatedVisibility(
                            visible = contentVisible,
                            enter = fadeIn(tween(Defaults.SCREEN_ENTER_DURATION)) +
                                scaleIn(
                                    initialScale = Defaults.DIALOG_SCALE,
                                    animationSpec = tween(Defaults.SCREEN_ENTER_DURATION, easing = FastOutSlowInEasing)
                                ),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxSize()) {
                        HomeBanners(
                            uiState = uiState,
                            onDismissUpdateSession = { viewModel.dismissUpdateForSession() },
                            onDismissUpdateVersion = { viewModel.dismissUpdateForVersion() },
                            onRetryUpdateCheck = { viewModel.refreshUpdateCheck() },
                            onDismissUpdateCheckFailure = { viewModel.dismissUpdateCheckFailure() },
                            onDismissMultiSourceHint = { viewModel.dismissMultiSourceHint() },
                            onManageSources = { openPage(HomePage.SOURCES) },
                            onDismissSourcesFailed = { viewModel.dismissSourcesFailedBanner() },
                            onDismissSourceUpdate = { viewModel.dismissSourceUpdateBanner() },
                            onShowChangelog = { showChangelogDialog = true },
                        )
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            key = { index -> HomePage.entries[index] }
                        ) { index ->
                            when (HomePage.entries[index]) {
                                HomePage.SOURCES -> {
                                    val snapshot = viewModel.getResolvedSourcesSnapshot()
                                    SourcesPage(
                                        sources = allSources,
                                        sourceVersions = snapshot.sourceVersionMap(),
                                        sourceChannels = snapshot.sourceChannelMap(),
                                        sourceUpdates = snapshot.sourceUpdateMap(),
                                        sourceAdditionalReleases = snapshot.sourceAdditionalReleaseMap(),
                                        onAuditSource = onAuditSource,
                                        sourceAudits = visibleSourceAudits,
                                        sourceErrors = snapshot.sourceErrorMap(),
                                        sourceSigningKeyFingerprints = snapshot.sourceSigningKeyFingerprintMap(),
                                        sourceSigningKeys = snapshot.sourceSigningKeyMap(),
                                        sourceSignerChanged = snapshot.sourceSignerChangedMap(),
                                        onTrustSigningKey = { sourceId, newKey ->
                                            coroutineScope.launch {
                                                patchSourceManager.trustNewSigningKey(sourceId, newKey)
                                                viewModel.retryLoadPatches()
                                            }
                                        },
                                        isLoading = uiState.isLoadingPatches,
                                        onToggleEnabled = { id, enabled ->
                                            coroutineScope.launch {
                                                patchSourceManager.setSourceEnabled(id, enabled)
                                                viewModel.retryLoadPatches()
                                            }
                                        },
                                        onAdd = { source ->
                                            coroutineScope.launch { patchSourceManager.addSource(source) }
                                        },
                                        onEdit = { updated ->
                                            coroutineScope.launch {
                                                patchSourceManager.updateSource(updated)
                                                viewModel.retryLoadPatches(forceRefresh = true)
                                            }
                                        },
                                        onRemove = { id ->
                                            coroutineScope.launch { patchSourceManager.removeSource(id) }
                                        },
                                        onReorder = { orderedIds ->
                                            coroutineScope.launch {
                                                patchSourceManager.reorderSources(orderedIds)
                                                viewModel.retryLoadPatches()
                                            }
                                        },
                                        onOpenPatches = if (isSimple) null else { sourceId ->
                                            coroutineScope.launch {
                                                patchSourceManager.switchSource(sourceId)
                                                navController.navigate(PatchesScreenRoute(
                                                    apkName = uiState.apkInfo?.appName ?: ""
                                                ))
                                            }
                                        },
                                        onRefresh = { viewModel.retryLoadPatches(forceRefresh = true) },
                                        enabled = !uiState.isAnalyzing,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                HomePage.APPS -> {
                                    HomeSplitLayout(
                                        uiState = if (activeApkInfo != null) uiState.copy(apkInfo = activeApkInfo) else uiState,
                                        padding = padding,
                                        sourceNamesByPackage = sourceNamesByPackage,
                                        patchesBySource = resolvedSnapshot?.patchesBySource.orEmpty(),
                                        patchSourcesForSelectedApk = patchSourcesForSelectedApk,
                                        selectedPatchSource = effectiveSimplePatchSource,
                                        onSelectPatchSource = { source ->
                                            selectedSimplePatchSource = source
                                            uiState.apkInfo?.packageName?.let { pkg ->
                                                viewModel.setPreferredPatchSource(pkg, source)
                                            }
                                        },
                                        patchesLoaded = patchesLoaded,
                                        onSortModeChange = { viewModel.setSortMode(it) },
                                        onShowDetail = onShowDetail,
                                        onShowDeviceApp = onShowDeviceApp,
                                        onFilterChange = { viewModel.setAppListFilter(it) },
                                        onRefreshDeviceInfo = { viewModel.refreshDeviceInfo() },
                                         onRetryDeviceLabels = { viewModel.retryDeviceAppLabels() },
                                        onInstallExistingApk = { showDirectApkInstall = true },
                                        onRetry = onRetry,
                                        onManageSources = { openPage(HomePage.SOURCES) },
                                        onClearClick = onClearClick,
                                        onChangeClick = onChangeClick,
                                        onContinueClick = onContinueClick,
                                        isSimple = isSimple,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

                // Custom error notification bar replacing Material3 Snackbar.
                uiState.error?.let { error ->
                    MorpheErrorBar(
                        message = error,
                        onDismiss = { viewModel.clearError() },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 24.dp, vertical = 20.dp)
                    )
                }

            }
        }
    }
}
