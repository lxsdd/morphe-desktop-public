/*
 * Copyright 2026 Morphe.
 * Read-only, per-source online release audit. Never patch or enroll a signer.
 */
package app.morphe.gui.ui.components

import app.morphe.engine.patches.PatchProvider
import app.morphe.engine.patches.RemotePatchSourceFactory
import app.morphe.engine.patches.SourceReleaseCandidates
import app.morphe.gui.data.model.PatchSource
import app.morphe.gui.data.model.PatchSourceType

/** A newly published source bundle is not evidence that an installed app needs an update. */
sealed interface SourceOnlineAudit {
    data object Checking : SourceOnlineAudit
    data class Checked(
        val alternatives: SourceReleaseCandidates,
        val comparableToLoadedVersion: Boolean,
    ) : SourceOnlineAudit
    data object Failed : SourceOnlineAudit
}

/** A local folder or GitHub PR has no stable provider release catalog to audit. */
internal fun mayAuditPublishedSource(source: PatchSource): Boolean {
    if (!source.enabled || source.type == PatchSourceType.LOCAL) return false
    if (source.type == PatchSourceType.DEFAULT) return true
    val parsed = source.url?.let(RemotePatchSourceFactory::parse) ?: return false
    return parsed.provider != PatchProvider.GITHUB_PR &&
        when (source.type) {
            PatchSourceType.GITHUB -> parsed.provider == PatchProvider.GITHUB
            PatchSourceType.GITLAB -> parsed.provider == PatchProvider.GITLAB
            PatchSourceType.CODEBERG -> parsed.provider == PatchProvider.CODEBERG
            PatchSourceType.DEFAULT -> true
            PatchSourceType.LOCAL -> false
        }
}

/** Ignore completion of a request if its source URL, channel or enabled state changed in flight. */
internal fun sameSourceAuditIdentity(start: PatchSource, latest: PatchSource?): Boolean =
    latest != null && latest.enabled && start.id == latest.id && start.type == latest.type &&
        start.url == latest.url && start.filePath == latest.filePath &&
        start.usePreRelease == latest.usePreRelease &&
        start.useExperimentalVersions == latest.useExperimentalVersions
