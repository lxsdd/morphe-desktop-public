/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.data.repository

import app.morphe.engine.patches.PatchProvider
import app.morphe.engine.patches.PatchRepository
import app.morphe.engine.patches.RemotePatchSourceFactory
import app.morphe.engine.util.Logger
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType
import app.morphe.gui.util.PatchSourceNaming
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Visible UI mode for coordinating patch loading across ViewModels. */
enum class ActiveMode { SIMPLE, EXPERT }

/** Manages [PatchRepository] instances and lifecycle for configured patch sources. */
class PatchSourceManager(
    private val httpClient: HttpClient,
    private val configRepository: ConfigRepository
) {
    private val repositories = mutableMapOf<String, PatchRepository>()

    private var cachedActiveRepo: PatchRepository? = null
    private var cachedActiveSource: PatchSource? = null

    private var cachedEnabledSources: List<PatchSource> = emptyList()

    private val _sourceVersion = MutableStateFlow(0)
    val sourceVersion: StateFlow<Int> = _sourceVersion.asStateFlow()

    private val _allSources = MutableStateFlow<List<PatchSource>>(emptyList())
    val allSources: StateFlow<List<PatchSource>> = _allSources.asStateFlow()

    // Active UI mode used to prevent inactive ViewModels from fetching patches.
    private val _activeMode = MutableStateFlow(ActiveMode.SIMPLE)
    val activeMode: StateFlow<ActiveMode> = _activeMode.asStateFlow()

    fun setActiveMode(mode: ActiveMode) {
        if (_activeMode.value != mode) {
            Logger.info("PatchSourceManager: active mode → $mode")
            _activeMode.value = mode
            _sourceVersion.value++
        }
    }

    /** Loads active and enabled patch sources from configuration. */
    suspend fun initialize() {
        configRepository.migrateSourceChannelFlags()
        val source = configRepository.getActivePatchSource()
        // Snapshot all configured sources before binding a cache. Older
        // configurations can contain two distinct GitHub origins sharing one
        // flattened signer/cache directory; block both before any load.
        refreshEnabledSources()
        cachedActiveSource = source
        cachedActiveRepo = getRepositoryForSource(source)
        Logger.info("PatchSourceManager initialized with source '${source.name}' (type=${source.type})")
        Logger.info("Enabled sources: ${cachedEnabledSources.joinToString { it.name }}")
    }

    /**
     * Switch the active source, persist it, and signal the UI.
     */
    suspend fun switchSource(id: String) {
        configRepository.setActivePatchSource(id)
        val source = configRepository.getActivePatchSource()
        cachedActiveSource = source
        cachedActiveRepo = getRepositoryForSource(source)
        _sourceVersion.value++
        Logger.info("Switched active patch source to '${source.name}' (type=${source.type})")
    }

    /** Returns true if the active source is a local file. */
    fun isLocalSource(): Boolean {
        return cachedActiveSource?.type == PatchSourceType.LOCAL
    }

    /** Returns local file path if active source is local, or null otherwise. */
    fun getLocalFilePath(): String? {
        val source = cachedActiveSource ?: return null
        return if (source.type == PatchSourceType.LOCAL) source.filePath else null
    }

    /** Returns display name of active patch source. */
    fun getActiveSourceName(): String {
        return cachedActiveSource?.name ?: "Morphe Patches"
    }

    /** Returns true if active source is the default built-in repository. */
    fun isDefaultSource(): Boolean {
        return cachedActiveSource?.type == PatchSourceType.DEFAULT
    }

    /** Returns cached [PatchRepository] for active source, defaulting to built-in repo. */
    fun getActiveRepositorySync(): PatchRepository {
        cachedActiveRepo?.let { return it }
        // Preserve the legacy uninitialized/local caller fallback, but never
        // substitute official patches for a selected malformed custom source.
        check(cachedActiveSource == null ||
            cachedActiveSource?.type == PatchSourceType.DEFAULT ||
            cachedActiveSource?.type == PatchSourceType.LOCAL
        ) { "Selected remote patch source is invalid; refusing official repository fallback." }
        return defaultMorpheRepository().also {
            if (!isLocalSource()) cachedActiveRepo = it
        }
    }

    /** Creates a [PatchRepository] pointed at default repository. */
    private fun defaultMorpheRepository(): PatchRepository {
        val remote = RemotePatchSourceFactory.build(
            PatchProvider.GITHUB,
            RemotePatchSourceFactory.DEFAULT_REPO_PATH,
            httpClient,
        )
        return PatchRepository(remote)
    }

    /** Source identity is mandatory: a broken custom URL must never load the official MPP. */
    fun getRepositoryForSource(source: PatchSource): PatchRepository? {
        if (source.type == PatchSourceType.LOCAL) return null
        if (_allSources.value.any {
            it.id != source.id &&
                PatchSourceDuplicateGuard.sharesAmbiguousLegacyGitHubCache(it, source)
        }) {
            Logger.warn("Ambiguous historic GitHub patch cache for source '${source.name}': no signer or MPP will be reused")
            return null
        }
        val parsed = source.url?.takeIf { it.isNotBlank() }?.let(RemotePatchSourceFactory::parse)
        val remote = when (source.type) {
            PatchSourceType.DEFAULT -> {
                // Built-in, nondeletable source may lack an explicit URL in old config.
                // Any contradictory configured URL is rejected instead of silently trusted.
                if (source.url.isNullOrBlank() ||
                    (parsed?.provider == PatchProvider.GITHUB &&
                        parsed.repoPath.equals(RemotePatchSourceFactory.DEFAULT_REPO_PATH, ignoreCase = true))
                ) {
                    RemotePatchSourceFactory.build(
                        PatchProvider.GITHUB, RemotePatchSourceFactory.DEFAULT_REPO_PATH, httpClient,
                    )
                } else null
            }
            PatchSourceType.GITHUB -> parsed?.takeIf {
                it.provider == PatchProvider.GITHUB || it.provider == PatchProvider.GITHUB_PR
            }?.instantiate(httpClient)
            PatchSourceType.GITLAB -> parsed?.takeIf {
                it.provider == PatchProvider.GITLAB
            }?.instantiate(httpClient)
            PatchSourceType.CODEBERG -> parsed?.takeIf {
                it.provider == PatchProvider.CODEBERG
            }?.instantiate(httpClient)
            PatchSourceType.LOCAL -> null
        }
        if (remote == null) {
            Logger.warn("Invalid or mismatched configured patch source '${source.name}' (id=${source.id}); no fallback")
            return null
        }
        return repositories.getOrPut(source.id) {
            Logger.info("Creating PatchRepository for source '${source.name}' (repo=${remote.repoPath}, provider=${remote.provider})")
            PatchRepository(remote)
        }
    }

    /** Returns active patch source configuration. */
    suspend fun getActiveSource(): PatchSource {
        return configRepository.getActivePatchSource()
    }

    /** Trusts [newKey] for [sourceId], invalidates refused release cache, and notifies observers. */
    fun trustNewSigningKey(sourceId: String, newKey: String?) {
        val source = _allSources.value.firstOrNull { it.id == sourceId } ?: return
        val repo = getRepositoryForSource(source) ?: return
        repo.trustSigningKey(newKey)
        _sourceVersion.value++
        Logger.info("Signing-key trust explicitly changed for source '${source.name}' (id=$sourceId)")
    }

    /** Clears cached repository data and notifies observers. */
    fun notifyCacheCleared() {
        cachedActiveRepo?.clearCache()
        _sourceVersion.value++
    }

    /** Returns snapshot of currently enabled patch sources across all modes. */
    fun getEnabledSourcesSync(): List<PatchSource> = cachedEnabledSources

    /** Pairs each enabled source with its corresponding [PatchRepository], or null if local. */
    fun getEnabledRepositories(): List<Pair<PatchSource, PatchRepository?>> =
        getEnabledSourcesSync().map { it to getRepositoryForSource(it) }

    /** Toggles enablement of a patch source and notifies observers. */
    suspend fun setSourceEnabled(id: String, enabled: Boolean) {
        configRepository.setPatchSourceEnabled(id, enabled)
        refreshEnabledSources()
        _sourceVersion.value++
        Logger.info("Source '$id' enabled=$enabled. Enabled now: ${cachedEnabledSources.joinToString { it.name }}")
    }

    /** Adds a new patch source and refreshes enabled sources. */
    suspend fun addSource(source: PatchSource) {
        configRepository.addPatchSource(source)
        refreshEnabledSources()
        _sourceVersion.value++
    }

    /** Removes a patch source by ID and clears its cached repository. */
    suspend fun removeSource(id: String) {
        configRepository.removePatchSource(id)
        refreshEnabledSources()
        // The default source is protected: only evict a repository if the
        // source was actually removed from persistent configuration.
        if (_allSources.value.none { it.id == id }) {
            repositories.remove(id)
        }
        // Removing the selected source changes the persisted active ID.
        // Quick/Expert must not keep patching with the removed source.
        val persistedActive = configRepository.getActivePatchSource()
        if (cachedActiveSource != persistedActive) {
            cachedActiveSource = persistedActive
            cachedActiveRepo = getRepositoryForSource(persistedActive)
        }
        _sourceVersion.value++
    }

    /** Persists reordered patch source IDs and updates active snapshot. */
    suspend fun reorderSources(orderedIds: List<String>) {
        configRepository.reorderPatchSources(orderedIds)
        refreshEnabledSources()
        _sourceVersion.value++
    }

    /** Keep release caches on a name/channel edit; only a changed endpoint
     * (provider/type or URL) can invalidate the existing repository instance.
     */
    suspend fun updateSource(updated: PatchSource) {
        val previous = _allSources.value.firstOrNull { it.id == updated.id }
        configRepository.updatePatchSource(updated)
        // The built-in source allows channel edits but rejects name/URL
        // changes. A failed disk write can also leave the old value intact.
        // Bind runtime identity to what was really persisted, not the form.
        refreshEnabledSources()
        val persisted = _allSources.value.firstOrNull { it.id == updated.id }
        if (previous == null || persisted == null ||
            previous.type != persisted.type || previous.url != persisted.url
        ) {
            repositories.remove(updated.id)
        }
        if (cachedActiveSource?.id == updated.id) {
            val actualActive = persisted ?: configRepository.getActivePatchSource()
            cachedActiveSource = actualActive
            cachedActiveRepo = getRepositoryForSource(actualActive)
        }
        _sourceVersion.value++
    }

    /** Syncs the official source name from the bundle manifest if different. */
    suspend fun syncSourceNameIfChanged(sourceId: String, newName: String) {
        val current = _allSources.value.firstOrNull { it.id == sourceId } ?: return
        if (current.name != newName && newName.isNotBlank() &&
            !PatchSourceNaming.isRawOrCorruptedName(newName) &&
            !PatchSourceNaming.keepConfiguredName(current.name, current.url, current.filePath)
        ) {
            Logger.info("Syncing patch source '${current.name}' (id=$sourceId) name from manifest -> '$newName'")
            configRepository.updatePatchSource(current.copy(name = newName))
            // A display-name correction must not discard an otherwise valid
            // parsed bundle or the repository's signer/release cache.
            refreshEnabledSources()
            _sourceVersion.value++
        }
    }

    private suspend fun refreshEnabledSources() {
        val all = configRepository.loadConfig().patchSource
        val enabled = all.filter { it.enabled }
        cachedEnabledSources = enabled
        _allSources.value = all
    }
}
