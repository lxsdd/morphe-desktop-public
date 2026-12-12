/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.config

import app.morphe.engine.MorpheData
import app.morphe.engine.SaveOriginalApk
import app.morphe.engine.util.Logger
import app.morphe.engine.util.PortablePaths
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

open class EngineConfigRepository(
    private val configFile: File = MorpheData.configFile,
) {
    private val mutex = Mutex()
    private var cachedConfig: EngineConfig? = null
    private val _configFlow = MutableStateFlow<EngineConfig?>(null)
    val configFlow: StateFlow<EngineConfig?> = _configFlow.asStateFlow()

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    open suspend fun loadConfig(): EngineConfig = withContext(Dispatchers.IO) {
        mutex.withLock {
            cachedConfig?.let {
                _configFlow.value = it
                return@withContext it
            }
            if (!configFile.exists()) {
                val default = EngineConfig()
                cachedConfig = default
                _configFlow.value = default
                return@withContext default
            }
            try {
                val element = json.parseToJsonElement(configFile.readText())
                val config = json.decodeFromJsonElement<EngineConfig>(element)
                cachedConfig = config
                _configFlow.value = config
                config
            } catch (e: Exception) {
                Logger.warn("Failed to parse engine config from ${configFile.absolutePath}: ${e.message}")
                val fallback = EngineConfig()
                cachedConfig = fallback
                _configFlow.value = fallback
                fallback
            }
        }
    }

    suspend fun saveConfig(update: (EngineConfig) -> EngineConfig) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = cachedConfig ?: if (configFile.exists()) {
                runCatching {
                    json.decodeFromJsonElement<EngineConfig>(json.parseToJsonElement(configFile.readText()))
                }.getOrDefault(EngineConfig())
            } else EngineConfig()

            val updated = update(current)
            val engineObj = json.encodeToJsonElement(EngineConfig.serializer(), updated).jsonObject
            mergeAndSaveJsonObject(configFile, json, engineObj)
            cachedConfig = updated
            _configFlow.value = updated
        }
    }

    suspend fun getGitHubPat(): String = loadConfig().gitHubPat

    suspend fun setGitHubPat(pat: String) = saveConfig { it.copy(gitHubPat = pat) }

    suspend fun setKeystoreDetails(path: String?, password: String?, alias: String, entryPassword: String) =
        saveConfig {
            it.copy(
                keystorePath = path?.let(PortablePaths::storableForm),
                keystorePassword = password,
                keystoreAlias = alias,
                keystoreEntryPassword = entryPassword,
            )
        }

    suspend fun setKeystorePath(path: String?) =
        saveConfig { it.copy(keystorePath = path?.let(PortablePaths::storableForm)) }

    suspend fun setDefaultOutputDirectory(path: String?) =
        saveConfig { it.copy(defaultOutputDirectory = path?.let(PortablePaths::storableForm)) }

    suspend fun setKeepArchitectures(keep: Set<String>) =
        saveConfig { it.copy(keepArchitectures = keep) }

    suspend fun setAutoCleanupTempFiles(enabled: Boolean) =
        saveConfig { it.copy(autoCleanupTempFiles = enabled) }

    suspend fun setOriginalApkRetention(mode: SaveOriginalApk?) =
        saveConfig { it.copy(originalApkRetention = mode?.name ?: "OFF") }

    suspend fun setAutoStartAdb(enabled: Boolean) =
        saveConfig { it.copy(autoStartAdb = enabled) }

    suspend fun setAutoRouteLinksAfterInstall(enabled: Boolean) =
        saveConfig { it.copy(autoRouteLinksAfterInstall = enabled) }

    suspend fun setDisableStockLinksAfterInstall(enabled: Boolean) =
        saveConfig { it.copy(disableStockLinksAfterInstall = enabled) }

    suspend fun setDeveloperOptions(enabled: Boolean) =
        saveConfig { it.copy(developerOptions = enabled) }

    suspend fun setBytecodeMode(mode: String) =
        saveConfig { it.copy(bytecodeMode = mode) }

    suspend fun setValidateFingerprints(enabled: Boolean) =
        saveConfig { it.copy(validateFingerprints = enabled) }

    suspend fun setVerifyWithSdk(enabled: Boolean) =
        saveConfig { it.copy(verifyWithSdk = enabled) }

    suspend fun setCustomAndroidSdkPath(path: String?) =
        saveConfig { it.copy(customAndroidSdkPath = path?.let(PortablePaths::storableForm)) }

    suspend fun setLastLocalPatchDir(path: String?) =
        saveConfig { it.copy(lastLocalPatchDir = path) }

    suspend fun setExcludedMppPatterns(patterns: List<String>) =
        saveConfig { it.copy(excludedMppPatterns = patterns) }

    companion object {
        val shared: EngineConfigRepository by lazy { EngineConfigRepository() }
    }
}

/** GUI and engine settings share one file and one read-merge-write lock. */
private val sharedConfigFileWriteLock = Any()

/** Never overwrite a corrupt config or write a partially serialized config in place. */
internal fun mergeAndSaveJsonObject(
    configFile: File,
    json: Json,
    newEntries: JsonObject,
) {
    synchronized(sharedConfigFileWriteLock) {
        val old = if (configFile.exists()) {
            // Fail closed: silently replacing corrupt data could erase signing
            // keys, owner preferences or a user's trusted source selections.
            json.parseToJsonElement(configFile.readText()).jsonObject
        } else JsonObject(emptyMap())

        val merged = old.toMutableMap()
        newEntries.forEach { (key, value) -> merged[key] = value }
        val serialized = json.encodeToString(JsonObject.serializer(), JsonObject(merged))
        val target = configFile.toPath().toAbsolutePath().normalize()
        val parent = target.parent ?: error("Config path has no parent: $target")
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, "${configFile.name}.", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { stream ->
                stream.write(serialized.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                // Rename a fully prepared file; never fall back to truncating
                // the original when another process locks it on Windows.
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
