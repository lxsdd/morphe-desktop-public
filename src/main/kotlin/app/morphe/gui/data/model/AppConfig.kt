/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.data.model

import app.morphe.gui.ui.theme.ThemePreference
import app.morphe.gui.ui.theme.ThemeStyle
import kotlinx.serialization.Serializable
import app.morphe.engine.PatchEngine
import app.morphe.engine.util.PortablePaths
import app.morphe.gui.util.FileUtils
import java.io.File

/** Application configuration stored in config.json. */

val DEFAULT_PATCH_SOURCE = PatchSource(
    id = "morphe-default",
    name = "Morphe Patches",
    type = PatchSourceType.DEFAULT,
    url = "https://github.com/MorpheApp/morphe-patches",
    deletable = false
)

/** Release tracking mode for a patch source. */
@Serializable
enum class FollowMode { FOLLOW_STABLE, FOLLOW_DEV, PINNED }

/** Version tracking preference and optional pinned release tag for a patch source. */
@Serializable
data class SourceVersionPref(
    val mode: FollowMode,
    val pinnedTag: String? = null,
)

/** Previously persisted per-view sort settings; retained for private Quick/Home migration. */
@Serializable
data class AppSortPreference(
    val criterion: String = "NAME",
    val direction: String = "ASCENDING",
)

@Serializable
data class AppConfig(
    val language: String = "system",
    val themePreference: String = ThemePreference.SYSTEM.name,
    val themeStyle: String = ThemeStyle.MORPHE.name,
    val backgroundType: String = "CIRCLES",
    val enableParallax: Boolean = true,
    /** Community discovery card is opt-in; never changes patch-supported update lists. */
    val showMoreAppsCard: Boolean = false,
    /** Local-only cosmetic launcher icons, visible in old configurations as before. */
    val showLocalAppIcons: Boolean = true,
    /** Set only after the owner explicitly accepts the third-party-source notice. */
    val communityNoticeAcknowledged: Boolean = false,
    val customAccentColorArgb: Int? = null,
    val lastCliVersion: String? = null,
    /** Legacy single-source version pin kept for config migration. */
    val lastPatchesVersion: String? = null,
    /** Legacy per-source version pin map kept for config migration. */
    val lastPatchesVersionBySource: Map<String, String> = emptyMap(),
    /** Release tracking preference per patch source ID. */
    val sourceVersionPrefs: Map<String, SourceVersionPref> = emptyMap(),
    val sourceChannelFlagsSeeded: Boolean = false,
    val cardFills: Map<String, MorpheFill> = emptyMap(),
    val globalCardFill: MorpheFill? = null,
    val useSharpCorners: Boolean = false,
    /** Cosmetic outlines only. Selected, focused and invalid controls retain their indicators. */
    val useOutlines: Boolean = true,
    val homeAppSortMode: String = "RECOMMENDED",
    val preferredPatchChannel: String = "STABLE",
    val useSimpleMode: Boolean = true,
    // Retain pre-2.1 keys: dropping them loses private Quick/Home device preferences.
    val useSimplifiedMode: Boolean = true,
    val groupPatchesByCategory: Boolean = true,
    val defaultOutputDirectory: String? = null,
    val autoCleanupTempFiles: Boolean = true,
    val keystorePath: String? = null,
    val keystorePassword: String? = null,
    val keystoreAlias: String = PatchEngine.Config.DEFAULT_KEYSTORE_ALIAS,
    val keystoreEntryPassword: String = PatchEngine.Config.DEFAULT_KEYSTORE_PASSWORD,
    val keepArchitectures: Set<String> = FileUtils.ANDROID_ARCHITECTURES,
    val autoStartAdb: Boolean = false,
    val developerOptions: Boolean = false,
    val lastLocalPatchDir: String? = null,
    val excludedMppPatterns: List<String> = emptyList(),
    val homeAppSortPreferences: Map<String, AppSortPreference> = emptyMap(),
    val autoRouteLinksAfterInstall: Boolean = false,
    val disableStockLinksAfterInstall: Boolean = false,
    val gitHubPat: String = "",
    val patchSource: List<PatchSource> = listOf(DEFAULT_PATCH_SOURCE),
    val activePatchSourceId: String = "morphe-default",
    // Persisted expand/collapse state for settings sections.
    val collapsibleSectionStates: Map<String, Boolean> = emptyMap(),
    // Latest version for which update notification was dismissed.
    val dismissedUpdateVersion: String? = null,
    val updateChannelPreference: String? = null,
    // True if the update channel was explicitly chosen in settings.
    val userDidChooseUpdateChannel: Boolean = false,
    // Dismissal flag for multi-source introduction banner.
    val multiSourceHintDismissed: Boolean = false,
    // Last viewed apps filter tab.
    val homeAppListFilter: String = "ALL",
    /** Preferred patch source name per app package name for Simple mode. */
    val preferredPatchSourceByPackage: Map<String, String> = emptyMap(),
) {

    fun getUpdateChannelPreference(): UpdateChannelPreference? {
        val raw = updateChannelPreference ?: return null
        return try {
            UpdateChannelPreference.valueOf(raw)
        } catch (_: Exception) {
            null
        }
    }
    fun getThemePreference(): ThemePreference {
        if (themePreference == "PURE_BLACK") return ThemePreference.AMOLED
        return try {
            ThemePreference.valueOf(themePreference)
        } catch (_: Exception) {
            ThemePreference.SYSTEM
        }
    }
    fun resolvedDefaultOutputDirectory(): File? =
        defaultOutputDirectory?.let(PortablePaths::resolve)

    fun resolvedKeystorePath(): File? = keystorePath?.let(PortablePaths::resolve)

    fun getThemeStyle(): ThemeStyle {
        return try {
            ThemeStyle.valueOf(themeStyle)
        } catch (_: Exception) {
            ThemeStyle.MORPHE
        }
    }
}

@Serializable
data class PatchSource (
    val id: String,
    val name: String,
    val type: PatchSourceType,
    val url: String? = null,
    val filePath: String? = null,
    val deletable: Boolean = true,
    val enabled: Boolean = true,
    val usePreRelease: Boolean = false,
    val useExperimentalVersions: Boolean = false,
)

@Serializable
enum class PatchSourceType{
    DEFAULT, GITHUB, GITLAB, CODEBERG, LOCAL
}

/** Release channel preference for update notifications. */
enum class UpdateChannelPreference {
    STABLE,
    DEV,
    /** Disable update checking. */
    OFF,
}


/** Old private Quick flag and upstream 2.1 Simple flag both remain authoritative. */
fun AppConfig.effectiveSimpleMode(): Boolean = useSimpleMode && useSimplifiedMode
