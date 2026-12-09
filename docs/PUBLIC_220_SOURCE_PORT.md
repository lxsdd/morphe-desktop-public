# Morphe Desktop Custom 2.2 / Patcher 2.8.2 — public-source compatibility candidate

## 2026-12-09 — Beta.16 candidate: Patcher 2.8.2 and source-load truth (UNRELEASED)

Verified upstream Desktop dev 5f08a863941c3bb496b5a5f5639b47e69b4171f1
(09 Dec) and published Patcher stable 2.8.2, official Patches stable 2.5.0,
experimental 2.6.0-dev.7 and Piko stable 3.12.0. These source releases
are NOT automatically app updates, and experimental APK versions remain
separately marked. Upgrade only to stable Patcher 2.8.2; do not silently
adopt 2.9 experimental APIs or unreviewed signed self-updating.

Port targeted upstream source lifecycle fixes: preserve intentional
source display-name overrides; a rename/channel edit retains its existing
repository/release/signature cache, while changed type/URL invalidates it.
Cache successful manifests and manifest failure hints per stable/dev
channel for at most 5 min, with explicit forceRefresh bypass. Explicit
online release audits remain separate, never "source current" from stale
cache. Keep classloader/slf4j symbols and report missing linked classes
as linkage errors, not falsely as a Patcher-version mismatch; true newer
manifest requirements still fail closed.

Public Ubuntu CI uses SHA256-pinned real stable official 2.5.0, experimental
official 2.6.0-dev.7, Piko 3.12.0, legacy official 2.1.0, legacy Amazon,
Froggo 1.2.4, Patched-Up 1.10.0 and AliExpress 1.0.7 MPPs. Real bundles
are read only, do not imply any APK patch/install success, app availability,
source signer enrollment or owner device acceptance. Regression tests
cover explicit refresh after failure, channel isolation, custom source
names and distinct linkage diagnostics.

Codeberg/Gitea provider support and the extensive new upstream add/edit
source UI are separate review candidates, not claimed implemented by
these narrowly verified changes. The upstream 09 Dec GmsCore/Cast fix
belongs to the separate officially authorized Casting product route and
is not imported here without its own qualification.

Both existing OPEN+DRAFT routes only, private canonical source and
public free-CI mirror kept byte-identical for all src/ and shared Gradle
files. No new writer, branch, merge, paid private CI, protected signer,
key trust, APK write, device action, zip distribution, older-release
cleanup or owner release approval implied. Source-only beta.16 candidate
must pass new exact public four-job CI and runtime/owner boundaries
before any separately approved publication.

---

## 2026-12-01 — Owner-approved beta.15 release retirement (PENDING OWNER-ACTOR LABEL)

Owner explicitly approved public beta.15 release and retiring **all older
published full Custom versions**. Live GitHub release inventory contained
exactly beta.13 and beta.14, so this existing protected release workflow now
allows a ONE-TIME beta.15-only exact retirement for those two **known** releases.
It checks each release tag, numeric ID, exact source SHA, ZIP asset and digest,
SHA256SUMS asset and digest. It refuses unexpected release inventory, missing
or changed approval, altered exact PR HEAD, unverified new ZIP, bad checksum
readback, or unfamiliar prior releases. Only after publication, full ZIP
download, checksum verification and independent new release asset readback
are the two old releases deleted. The beta.13 historical cleanup remains
unchanged. No wildcard cleanup or future-version automatic retirement.

The security gate `github.actor == github.repository_owner` and the
`morphe-public-preview-approved` PR-label trigger remain mandatory.
Chat/managed GitHub App labeling is NOT proof of owner action; only the real
GitHub repository owner's own PR label action can authorize this workflow.
No merges, private CI, local APK/device writes, secrets or extra branches.

---
 
## 2026-12-01 — Beta.15 final source follow-up: truthful run completion and verified source identity (UNRELEASED)

Quick patching now persists its single, run-bound history record *before*
the success animation and completed result. Failure to write history remains
a visible warning and cannot grant seen-patch status. A secondary seen-patch
cache write failure is logged without corrupting the successful persisted
history. Expert patching re-captures every selected MPP's manifest and SHA at
run time; a previously proven remote source ID survives only where the same
source's exact digest and manifest version are still identical. Missing,
changed, version-conflicting and name-only sources remain UNVERIFIED.

PatchService's read-only listPatches() previously created an extra MPP temp
copy that it never passed into the loader, wasting I/O and leaving a
delete-on-exit file on Windows. The loader already checks compatibility and
creates its own classloader-safe shadow copy; the useless intermediate copy
was removed, not the real shadow protection. Synthetic Kotlin and public
production-wiring regressions cover positive and negative source-identity
retention, early Quick history, cache failure isolation, and single-copy
read-only listing.

Source-only follow-up on the same authorized Drafts. No private CI, merge,
tag, release, upload, signer, keystore, original APK or device mutation.
Exact public 4-job CI and private/public source parity remain mandatory.

---

## 2026-12-01 — Beta.15 source candidate: immutable MPP execution evidence, history fail-closed (UNRELEASED)

Direct production-path audit found two independent end-to-end truth gaps. In Quick
mode, source SHA/manifest evidence used to be read from mutable cached paths
*after* the engine executed private MPP copies; a source refresh could silently
bind unrelated bytes to history. Quick now freezes exactly the selected MPP
manifest/version/ID/SHA evidence **before** execution. PatchService copies
those MPPs into isolated temporary execution files and refuses any copy whose
digest disagrees with that frozen evidence. Seen-patch writes use only the
captured successful run and are suppressed for changed or unverified bundles.
Malformed/missing evidence fails before patching.

Expert mode no longer accepts filename-derived versions or name-only source IDs
as verified history. It captures all executed MPP files afresh on the IO
dispatcher before calling PatchEngine. The engine independently verifies
every supplied source snapshot SHA against every selected bundle in positional
order *before* patching, and SafeApkPublisher retains its unchanged-file
gate before publishing output. Standalone unverified GitHub sources remain
UNKNOWN, not incorrectly current.

After an output was published, PatchEngine previously caught a history save
exception and still returned success=true, even though its provenance and
update display could be stale. A failed mandatory history write now yields a
clear unsuccessful operation with the existing output path explained; Expert
does not navigate to installation. Quick continues to use its single
source-verified history writer and visible warning. No original APK is
implicitly deleted or moved and no device, signing, owner, patch selection,
configured source, keystore or private CI behavior was altered.

Synthetic native tests cover immutable copies after source replacement,
mutation before copy, source order/count/hash mismatch, unknown and conflicting
source identities, corrupted/missing evidence, and success/failure completion
with and without mandatory history. Candidate version 2.2.0-beta.15 only.
Private/public exact source parity and public four-job CI must still qualify
the FINAL SHA. No branch, tag, artifact, release, merge, installer, APK/device
write, secret access or legacy-release deletion authorized or performed.

---

## 2026-12-01 — Quick-mode exact source provenance and single history writer (UNRELEASED)

Original-code audit found Quick mode recorded version guesses from MPP filenames,
could include bundles never passed to that patch run, and wrote history twice:
once inside PatchEngine with incomplete provenance, then again with guessed
sources. Quick now freezes exactly the selected MPP files for a run; its
post-patch history uses the same manifest, SHA-256 and exact-file source
identity checks as repatching. A dedicated PatchService flag disables only
Quick mode's duplicate engine history write; other callers retain their
default history behavior. A Quick-mode history-save failure is explicitly
shown as a warning after a successful APK patch and cannot mark patches seen.
Seen-patch recording is scoped to the files actually supplied to the run.
Synthetic Kotlin regressions cover selected versus unrelated bundles,
misleading filenames and missing source sets. This is source-only; no
device/APK, signer, source configuration, release or cleanup was performed.

---

## 2026-12-01 — History file-lock hardening (UNRELEASED)

The fixed `patched-apps.json.lock` sibling is now exclusively OS-locked
across the entire disk comparison and JSON replacement. This closes the
compare-to-rename gap between cooperating Morphe Desktop processes. Busy
lock acquisition fails immediately without modifying the original history,
the lock sidecar is intentionally kept between writes, and stale caches
still fail closed after another writer finishes. New regression tests cover
concurrent lock contention, preserved history, recovery after unlock and
stale deletion. Older releases or external programs that ignore this lock
cannot be made safe by our lock alone. No APK, device, key, signer, bundle or
owner-identity policy changed. This is source-only; exact public native CI
must qualify the final SHA before any future distribution.

---

## 2026-12-01 — History audit follow-up: stale writers and forward schema (UNRELEASED)

Additional original-code review found that two simultaneous desktop instances
could load the same patch history and then silently overwrite each other's
later entries; a future serialized schema version could also be downgraded by
an older program due to ignoreUnknownKeys. A history store now retains the exact
successfully decoded source text and rejects a write if the on-disk text changed
since that load; after a successful atomic move the reference advances.
Unknown schema versions refuse reads/writes rather than losing fields.
Positive/negative Kotlin regressions cover two competing stores, an externally
created history after an empty load and future-version JSON. This is optimistic
fail-closed protection, NOT a claim of fully atomic cross-process file locking
against simultaneous writes between compare and rename. Other original APK,
signer, package ownership and source trust boundaries are unchanged.

---


## 2026-12-01 — Post-beta.14 audit: repatch provenance and fail-closed history (UNRELEASED)

Review of existing repatch-history evaluation revealed that a newly
patched application can remain unchecked when source metadata is stale. Real source analysis revealed that simple repatch snapshots could
take patch versions from filenames and even fall back to the *previous*
recorded version; multiple MPPs could all borrow a chosen source display name.
Capture now reads the actual bundle manifest first, uses the resolver version
only for the exact loaded file, hashes the chosen MPP, and assigns the stable
source ID only after one unambiguous loaded-file or configured LOCAL-file
match. Manifest/resolver version conflicts and standalone unmatched files
remain unverified, never falsely current. Both initial simple patch and
repatch routes use this one source-by-source capture.

A second independent data-integrity audit found that PatchedAppStore previously
silenced every failed history write while emitting a change, and silently
replaced corrupted/unreadable JSON with an empty in-memory history that could
overwrite original records on the next upsert. Store load now fails closed on
unreadable history; atomic temp writes use unique names and only retry on
AtomicMoveNotSupportedException; write errors propagate; the store emits
changes only after successful persistence. Existing user history and APK
files are never deleted or rewritten by this migration.

Synthetic regression tests verify false filenames, source-name collisions,
two distinct MPPs, local sources, manifest-versus-resolver disagreement,
missing bundles, corrupt history preservation, write failures and temp-file
collision. Offline/cached-only sources (e.g. unavailable Hoodles) still
require an online freshness check; a successful APK repatch is NOT proof
that the upstream source was checked. On-device installation is distinct.

Existing private PR #13 and public PR #50 only. Published beta.14 remains
unchanged; no release or cleanup, no private billed CI, signing, installation,
device or user APK write. Exact new 4-job public CI required.

---


## 2026-12-01 — Custom 2.2.0-beta.14: upstream 2.6 per-source build fix

Current official Desktop dev `392c66aa4eb3c57fc2a81422f5b90fb7a224d4ea`
(2026-11-30, 2.6.0-dev.1) includes upstream source-isolation
fix `d3f421e4f0db37251540d0450c2980c299369ae2`. Custom now
narrows APK phone/TV/Wear patches per actually loaded patch source, in
simple patching, history repatching, patch selection and actual PatchEngine
bundle execution. A form factor from one bundle no longer strips patches
from another source that declares no build split. Read-only synthetic
tests exercise phone/TV/unknown APKs and sources that do/do not split.

The 4/4-qualified post-beta.13 grouped changelog, recorded build-code
eligibility and separate installed APK/source freshness results are
included without other behavior changes. Stable Patcher 2.7.0 remains
pinned; signed in-app self-updater from upstream is excluded pending
independent release/owner/credential security review. Candidate version
2.2.0-beta.14, not released until exact 4-job public CI and owner-gated
Windows ZIP readback. The existing beta.13 full Windows ZIP must remain
available; no prior release deletion in beta.14. Source-only work stays
within existing private PR #13 and public mirror PR #50, without
private billed CI, merge, device/APK, keystore or signer actions.

---


## 2026-11-30 — Device diagnostics: APK identity is not patch freshness (UNRELEASED)

The technical device card now displays source freshness as a separate read-only
second line: relevant scoped change, checked without relevant change, incomplete
check, or installed APK not byte-verified. A valid APK hash and a different
current keystore cannot imply source freshness, and an unverified clone cannot
inherit another installed package's historical source proof. German/English
Compose labels and synthetic positive/negative identity regressions included.
This complements the grouped changelog/build-exact audit in the same drafts.
No change to signer, installer, ADB, selected sources, APK data or release.
Owner's published beta.13 is unchanged; new exact public four-part CI required.

---


## 2026-11-30 — Post-beta.13 patch-update evidence repair (UNRELEASED)

User screenshots of 18 relevant installed applications exposed a real missed
scope: official changelog groups such as `YouTube / YouTube Music - Force original
audio` did not match either app. Exact group member matching, retained release
bounds, experimental-support-only exclusions and name-collision negatives are
now covered by synthetic Kotlin tests. Source-level patch update evidence now
requires a *loaded* latest signed bundle with a package, recorded version and
versionCode-compatible patch, never only a new tag or package membership.
Sources with an explicitly empty historical patch selection are excluded.
The existing read-only latest metadata resolver now recomputes scoped patch
proof, not just app version suggestions. User-selected pinned patching inputs,
signer/owner, ADB, original APK and fallback protections remain intact.
Unknown/missing metadata remains UNKNOWN, not a confirmed update or zero.

Existing private PR #13 and public mirror PR #50 only. This is post-beta.13
source work, not a new binary; public exact-SHA native CI is mandatory.
No release, tag, branch, merge, private CI or device/APK/keystore writes.

---


## 2026-11-30 — Beta.13 Patcher 2.7.0 / ARSCLib API migration (unreleased)

**Corrective safety qualification:** After the first CI run, an old 2.5
source-contract assertion and one GUI call passing a deleted BytecodeMode
parameter were identified and fixed. More importantly, the new 2.7
isolated merge workspace makes obsolete the earlier cleanup of `tmp_<hash>`
directories **adjacent to the user-provided original APK**. That deletion
code was removed; a new synthetic negative regression creates a
source-adjacent sentinel directory, forces a malformed split merge and
requires the sentinel to survive untouched. No original APK is implicitly
moved, replaced or deleted.

Source pin: official Morphe Patcher **2.7.0** (released 2026-11-30),
ARSCLib **e016e76dcc** (matching official Desktop 2.5.0). This is a
real dependency/API migration, not merely a version-label change.

The official 2.7.0 library removed BytecodeMode and changed its split
merging interface. The old CLI --bytecode-mode flag is explicitly gone;
the stored legacy bytecodeMode field is tolerated without applying it.
PatchEngine uses ApkMerger.mergeBundle() with an isolated session workDir,
retains the old Custom SplitBundleArchiveGuard **before staging or extraction**,
and retains unique original source targeting with no device-based split
selection, no signer/owner/source-provenance bypass and no silent deletion of
original APKs. Patcher's shared split extractor adds its own path containment
checks. Existing independent archive-path/ABI/version-code and signed-bundle
tests remain in place.

New signed patcher bundle manifest tests check a compatible 2.7 bundle,
a newer 3.0-required bundle blocked before loading, and a legacy major still
eligible only for separately gated loading. The real official + community
source fixtures keep their independent pinned SHA-256 and signer expectations;
the source CI also asserts the changed APIs and protected release metadata.
This does not constitute real device, root-mount, signing or Android
installation acceptance.

Exact 4-job public CI on the **new** HEAD is mandatory. No private CI,
new branch, merge, distribution, new owner grants, hardware action, release,
or removal of released beta.11 is implied by these source changes.
Official Desktop batch/auto-install still requires its own Owner/ADB-guarded
integration. Version advanced to **2.2.0-beta.13** as an unreleased candidate.

---

## 2026-11-30 — Beta.12 development candidate: upstream multi-build patch isolation

Upstream Desktop v2.5.0 (build-specific patch presentation, form-factor separation)
and Patcher v2.7.0 (manifest form-factor detection) were compared with the
published full Custom beta.11. This is a selective, source-compatible backport
for the existing qualified Patcher **2.5.0**, not a blind Patcher ABI update.

Changes across real UI and engine paths:
- Inspect only the actual selected original APK or its unambiguously selected
  split-archive base manifest, with bounded manifest bytes. Required watch,
  automotive and TV device features plus TV-only launcher determine the class.
  Unknown/unsafe/malformed archives do not yield a guessed build; multiple
  classes must actually be declared across enabled sources before narrowing.
- Narrow Home patch candidates, interactive patch selection and actual
  PatchEngine bundle/direct patch execution. Even explicit force-compatibility
  does not bypass the wrong form-factor exclusion. Keep exact versionCode/ABI,
  signer, bundle preflight and owner/ADB checks intact.
- Preserve saved patch selections, per-patch options and already-seen patch names
  belonging to other builds of the same original package; default saves for a
  single build still replace its own previous choices. No implicit APK/device/
  signing/configuration writes added.
- Add native positive/negative manifest/split/selection/preference regression
  tests; add explicit public production-path CI guard and exact source manifest.
  Gradle identifies the next unreleased candidate as **2.2.0-beta.12**.

The official Batch/auto-install feature and Patcher 2.7.0 merge/DEX/API
migration remain separate review items due to interaction with Custom's
strict target-device, signature, original-APK retention and split guards.
No upstream device actions have been ported. No release, merge, private CI or
hardware actions are part of this source-only candidate. Real Windows GUI/
original APK/device acceptance remains separate from automated tests.

---

## 2026-11-30 — Custom 2.2.0-beta.11 source candidate; upstream 2.5 signing correction

The owner's restored manual CHAT writer scope applies only to existing private PR #13 and
public source mirror PR #50. The 2.5.0 upstream fix f23031b is selectively ported:
an explicitly empty custom keystore entry password is preserved by EngineConfig and
by SigningSection verification/export. Default generated keystore credentials are not
changed. The exact source also adds Kotlin positive/negative regressions and advances
both repositories' Gradle version to 2.2.0-beta.11 for a future monotonic Windows beta.

Patcher remains pinned at 2.5.0; upstream 2.7.0 split/ABI/runtime changes and
new upstream batch/auto-install/self-updater are NOT blindly imported. Existing
device, owner, signer, bundle, fallback, source-provenance and force guards remain
unchanged. No real keystores/APKs/devices or user files were touched.

Qualification status at source preparation: **PENDING exact new public 4-job CI**,
private/public exact src blob parity, owner's Windows runtime acceptance and
distinct owner release approval. No private CI, merge, tag, artifact upload,
release or cleanup was authorized by this source-only step.

---

## 2026-11-16 — complete Custom beta.6: unified update proofs and readable status UX

Owner-approved source implementation only; release NOT approved. Public remains
the byte-identical **full Custom application** build/CI mirror, not a smaller
Core product. The historical full-beta.5 user screenshot exposed misleading
update counters and raw diagnostic labels.

Changes in this candidate:
- One three-valued per-app update proof (AVAILABLE / CURRENT / UNCHECKED),
  combining completed app-scoped source changelog checks with channel-specific
  supported app version metadata. An old PATCHED_WITH_UPDATES history marker
  or a new unrelated repository tag alone cannot create a confirmed update.
- Full positive proof survives unrelated incomplete sources, but the unchecked
  sources remain explicitly visible. Missing supported target after a
  completed compatible-catalog check is not incorrectly considered an
  uncompleted app check.
- Device updates are resolved against exact installed package/version,
  currently loaded supported targets and exact APK identity for patch
  provenance. Separately installed YouTube/Messenger-style renamed packages
  cannot inherit the stock app's update. Different current signing keys
  remain diagnostics, not updates or proof of incompatible installation.
- App-history counters now identify their scope. Device update counters use
  unique installed package IDs; combined app+patch updates count once.
  Unresolved source reasons appear with their app/source names and the normal
  device list shows Current / Check pending / Compatible update / Unsupported
  without promoting hash/signer state to an update.
- Positive/negative tests for both channels, source tag drift, incomplete
  metadata, signed-build identity, renamed originals, unsupported versions,
  simultaneous app+patch updates, stale historical flags, and detail decisions.
- New beta version `2.2.0-beta.6` is deliberately above already released
  beta.5. No private CI, merge, release or physical device/user file activity.

Qualification: Run the public exact-SHA 3-OS source tests and separate
desktop JAR integrity job, repair any regressions and mirror all `src/`
Git blobs + Gradle version to private Draft #13 before seeking a distinct
owner-controlled beta.6 release. Preserve all signer/owner/source safeguards.

---


## 2026-11-16 — full Custom source reunification / public CI candidate (not yet qualified)

Owner requirement: the public repo is **only a source-identical public CI and distribution
mirror** of the complete Morphe Desktop Custom. It is NOT a second product or a
reduced Core edition. The public 2.2 Core Preview releases are historical,
superseded, and must not be treated as the newest complete Custom build.

Audited original 2.1.1 baseline: all shared `src/` files on private
`a304e4af8a37691c3550ee80e222df1ad2558082` and public
`200e810bd5220ba292f85c9381781661320183b9` had identical Git blobs.
The 2.2 parallel branch divergence must be repaired without dropping either
the complete Custom device/signature/ownership/Quick/Expert features or the
new public community, settings, icon and update fixes.

This public candidate keeps the full existing 2.2 UI/patcher build and brings
the private-only CLI background update-check behavior, cache safeguarding,
five-category cache accounting, historic app-icons cache readout (read-only),
outline configuration regression, and original data directories into the
same distributable source. The newer memory-only launcher icon implementation
supersedes the earlier scratch-writing private implementation. This is a
behavior-preserving consolidation; no user files are read, written or deleted
in source integration. Owner-only release gate and exact four-job public CI
remain fail-closed, with no private CI charge.

The version identity is now `2.2.0-beta.5`, denoting a **complete Custom beta**
rather than the earlier `2.2.0-core-preview.2`. Real Windows UI acceptance,
complete 12-app source-specific update proof and exact cross-repository src
parity are **not yet established** until the private PR is also synchronized.
No release has been authorized for this new SHA.

---


This **unreleased** public branch preserves the existing public Custom 2.1.1 beta.4 and its safety behavior. It does **not** declare a completed Desktop 2.2.0 migration, a Windows UI acceptance, or authorization to publish any executable.

## Fixed upstream pins

- Official Morphe Desktop v2.2.0 stable: `3c643a3edb1e6f05aac9b6d1005c38b197d399fc`
- Official Morphe Patcher v2.4.0 stable; aligned ARSCLib `50418a07a8`
- Public Custom base: `200e810bd5220ba292f85c9381781661320183b9`
- Only standard public GitHub-hosted runners are eligible. No private repository checkout and no GitHub Actions artifact uploads.

## Product changes from official, publicly licensed source

- 2.4.0 patcher engine and matching ARSCLib/Ktor pins with the required resource-table getter/writer changes and version/ABI/form-factor metadata model; preserve the installed-app label provenance and per-device safeguards already in public beta.4
- Upstream case-insensitive patch-option matching and index override with regression coverage
- Safe output app-folder names on Windows with invalid-character regressions
- OBB extraction and forwarding to PatcherConfig for supported split bundles; retain the existing Custom absolute/safe bundle-staging function and workspace cleanup guards
- Build-code- and form-factor-aware optional APK web search links; keep stable/experimental recommendation separation, Custom readable package names and existing app identity protections
- Upstream HTTP download stream lifecycle correction and snapshot metadata matching without weakening pinned patch bundle signer verification
- Positive/negative package and option regressions; existing signed official and legacy community MPP tests updated for Patcher 2.4.0, including future-Patcher rejection

## Security / release boundaries

Source is drawn **only from already-public Custom beta.4 and official Desktop v2.2.0**, with conservative public-only edits. There are no imported private keys, personal devices, decrypted user data, local machine paths, private release artifacts, or private repository tokens. The generated `tools/public_beta_source_manifest.tsv` pins all releasable source, resource, and build files to their exact Git blob SHAs. Public CI must pass on the **exact** public PR SHA before the candidate can be considered qualified. A passing public SHA is **not** proof that the different private PR #13 SHA passed.

No merge, release, APK build publication, device operation, private-account runner minutes, new cost or agreement is authorized by this branch. The full official 2.2.0 settings/navigation/icons and remaining GUI integration are still outstanding.

## 2.2 local icon UI subsection (same public candidate)

The official 2.2.0 launcher-resource renderer is wired to the existing Custom patched-history cards. Only already-existing local APK/APKM/APKS/XAPK paths are queried, asynchronously; missing or malformed resources retain the initials and existing Custom fills/names. ZIP resources are bounded to 16 MiB each, nested split APKs are streamed without writing temporary copies, and the in-memory cache is invalidated on file size/mtime changes. It performs **no ADB/device access, no disk icon cache and no private key/history writes**. Icon data is presentation-only, not APK/signature/ownership proof. Native negative tests cover missing, corrupt and changed archives. The full settings/navigation and device-icon port remains separately gated.

## 2.2 granular storage and cache subsection (same public Custom UI)

An integrated Storage section is added **inside the existing Custom System settings tab**; it does not replace private/custom navigation or require ADB. Four categories distinguish downloaded .mpp/.jar bundles, local logs, transient workspace files, and repository avatar cache. Bytes and file counts are collected off the UI thread. Per-category deletion is **disabled while patching** and requires an explicit user confirmation. The patch-download category uses the existing signer-pin-preserving deletion primitive and refreshes patch-source observers; avatar deletion clears avatar memory. No app icon data is persisted by the local icon renderer, so no misleading on-disk icon-cache category is presented.

User-facing storage strings are available in default English and German, with normal default-locale fallback for other translations. Native tests verify that downloaded package counts exclude signing.key, refused-signature metadata and other retained source preferences, and that confirmed downloaded-patch cleanup preserves these files. This is a source-level UI capability; no user file was deleted during development and Windows GUI owner acceptance is still outstanding.

## 2.2 settings search/deep-link subsection

The established Custom Settings **modal** now has a bilingual, content-aware search in the left rail. It indexes only static localized UI labels and descriptions for 22 real controls/sections (not any PAT, signing password, keystore path or user/device data). All whitespace-separated terms must match. Selecting a result routes to the existing Appearance/Advanced/System tab and requests bring-into-view for the *actual* label/toggle/collapsible panel; guarded advanced panels expand but their values are **not** changed. Appearance controls hidden by monochrome and link controls hidden by their parent toggle route to the visible parent instead of silently toggling a preference. Normal navigation and prior explicit close controls remain intact.

Native positive/negative tests cover German accents, mixed-case multiword queries, cross-category search, blank/unknown terms, duplicate routes and dependent control targeting. These changes preserve existing SettingsDialogHost persistence and security, with no device API, write or release behavior changed. Public CI on the exact new source SHA must pass Windows/macOS/Linux and JAR integrity. Owner GUI interaction/visual acceptance remains unverified.

## 2.2 community-patch discovery and Appearance setting (opt-in)

An optional `More apps` card from official Desktop 2.2 is integrated into the existing Custom **ALL** supported-apps list and managed by a persisted Appearance toggle. It is **off by default** on migrated config and is never shown for Yours, Device, App Updates, Patch Updates, loading, errors, empty catalogs, or a nonblank search filter. It makes no claim that third-party apps/versions are supported or that an app update exists. It does not feed patch-source or update detection and never silently installs patches or touches user devices.

The official public external URL is `https://morphe-patches.software`. On first click, a bilingual risk notice explains independent-source security/compatibility and requires explicit confirmation before opening the browser. Acknowledgement is persisted only by that confirmation; cancellation makes no config change. The card/toggle share root Compose state and the existing ConfigRepository, preserving prior Custom settings and per-app selection. Static settings search now includes the new toggle. Positive/negative native tests check default-off schema migration, serialization round-trip and exclusion from update/device/filtered lists. The feature does not change the protected source's trust/verification or update-owner gates.

**Cost/licensing boundary:** the new files and translations are public-safe source, not a release or third-party patch endorsement; exact public CI must qualify 637/637 blob pins on Windows/macOS/Linux and the independent JAR job. The private product branch and public beta.4 remain untouched.

## 2.2 local launcher icon visibility and verified device inventory source

The existing 2.2 local APK icon renderer is now controllable with an Appearance toggle, persisted via the shared ConfigRepository and provided to all Compose cards via root state. Previous installations default to **visible**, matching the already-shipped public candidate. Disabling icons prevents local file-stat probes and extractions in the composable, shows the original initials, and changes neither patch installs nor package/signer ownership metadata. English/German localized labels and static settings-search routing are included; no sensitive data is indexed.

The Custom device inventory may reuse **only existing local patched history** launcher icons, and only when the selected installed package matches the recorded installed package, its version matches, an explicit 64-digit output SHA-256 exists, and the inventory's *exactBuildVerified* attestation is true. Unknown, stale, changed, renamed, other-device or unverified packages always use the initial, never a misleading historical icon. No ADB icon reads/pulls, device mutations, private keystores, persistent icon caches or new privileged calls are introduced.

Pure regressions cover positive exact-match, negative null/changed version/package/hash and unset attestation, unchanged package fallback, old config default, and serialization round-trip. This is a source-only Draft requiring full exact-commit Windows/Linux/macOS native tests and JAR validation, not owner hardware GUI acceptance or publication.

## Supported build-code visibility and qualified searches

The Custom supported-app overview, expanded stable/experimental version chips,
patched-app source details, and read-only installed-device detail now print **every
catalog-required Android build code** for that version in stable numeric order.
A version with no build-code restrictions retains its previous label. The
existing source-specific stable/experimental division and confirmed update
counts are unchanged; a version name alone is not claimed to match every APK
build. Long chip labels can reveal their full contents via the existing tooltip.

Optional web-search actions in expanded source and device details now use the
same per-version, ABI-aware and form-factor-aware query builder as the main
supported-app catalog. If patch metadata supplies just one build code but no
ABI mapping, that exact code is kept; ambiguous unqualified multiple build
codes are never reduced to an invented primary build. Experimental web lookup
remains explicitly optional and never changes stable update eligibility,
downloads, installed APK metadata, signer or ownership facts.

Native positive/negative tests exercise unqualified/single/multiple build
metadata, deterministic formatting, stable-versus-experimental isolation,
duplicate experimental suggestions, and version/build/form-factor query
construction. No user device, local file, keystore, private source or public
binary is modified. Source-only Draft, awaiting exact public 3-OS and JAR CI;
not an owner-tested new version.

## 2.2 appearance outlines: preserved Custom navigation and semantic indicators

The official Desktop 2.2.0 optional *Outlines* control has been adapted to the
existing Custom **Appearance tab in its established Settings modal**, with
persistent `AppConfig.useOutlines`, root Compose state, English/German text and
search/deep-link targeting. The default remains `true` so existing user
configurations retain their current look without migration or value loss.
Turning it off is purely visual; it changes no APK, app version, patch source,
trust, signer, ADB, owner or installation operation.

Shared design-system `MorpheTheme.outlines`, `outlineStroke` and
`Modifier.outlineBorder` drive the live appearance for Custom application
cards (monochrome and gradient), buttons, badges, interactive chips, avatars,
device controls, navigation pills, dropdowns, text/search fields, panels,
tooltips and color-picker decoration. Critical semantic indicators override
the decorative preference: explicit OUTLINED/DANGER actions, text input error
and focus states, expanded dropdowns, active navigation and the device-offline
retry indicator retain their outlines. Error bars, selected swatch rings and
existing confirmations remain visible. Default normal borders and the
unchanged modal close controls are retained when enabled.

No wholesale upstream settings-page route was copied over the private Custom
modal: the existing search, explicit dismiss button, ADB identity, sources and
signing panels are preserved. Native tests cover absence/default-on schema
migration, persisted default-off settings round-trip, static searchable
localized outlines terms, and positive/negative mandatory-border policy.
Generated resource keys and complete Gradle/JAR qualification are required
on the **exact public SHA**. This is a source-only Draft, not a 2.2 release or
Windows GUI owner acceptance.

## 2026-11-16 upstream application names and owner-gated public Windows download

The official Morphe Desktop 2.3.0-dev line introduced form-factor display and,
after dev.1, an upstream repair for applications whose manifest label is an
Android `@string/...` resource. This Draft imports **only that focused app-name
repair** from the public upstream commit
`dc09eb9e0f71dfa156ada236d00d1a4d60ad29c9`, not an unreviewed wholesale
2.3 development update. A plain APK's `resources.arsc` and an APKM/APKS/XAPK
bundle's nested base.apk table can now resolve the actual app display name
without requiring a patch bundle. Existing public bundle base-selection
logic, exact-version update rules, patch identity and signer guards are not
replaced. The nested resource table has a 32-MiB **decompressed** read cap;
missing or corrupted tables retain original manifest inspection safely and
do **not** invent a friendly name. Synthetic native regressions exercise
literal names, referenced names, APK and bundled base.apk lookup, absent and
malformed tables and package identity preservation. No APK/device/user file
was touched during source development.

The official Patches stable channel is still 2.2.0 as checked on Nov 16,
while 2.3.0-dev.9 is experimental (YouTube downloads and debug changes).
Its existence must not be advertised as a stable application update unless
an actually configured, compatible patch source and its app-specific supported
versions prove it. Desktop 2.3.0-dev.1 form-factor badges and history
migration are **not** silently enabled in this build.

**A complete owner-gated release route is staged, not activated.** The new
`.github/workflows/public_preview_delivery.yml` is restricted to the
public repository and only a same-repo candidate PR, plus a deliberate
`pull_request labeled` event with the exact label
`morphe-public-preview-approved` applied by the GitHub repository owner.
Source synchronizations, regular CI, unrelated labels and chat continuations
cannot trigger any distribution. It verifies the *live exact PR HEAD* against
the approved event SHA, checks all **four** completed public CI jobs on that
SHA (Ubuntu/Windows/macOS native + JAR integrity), re-verifies the full pinned
source manifest and Compose resources, independently rebuilds Windows with
native tests, checks the single executable JAR and packaged ZIP entries,
creates a complete Java-21-compatible Windows launcher ZIP with LICENSE,
NOTICE, README, provenance and SHA-256, and then downloads the *actual*
published GitHub Releases asset to independently verify exact ZIP bytes and
checksum manifest. It publishes only a uniquely SHA-named **public prerelease
preview** and refuses to overwrite any existing release. Existing public
beta.4 and private rollback artifacts are **not removed**. The 2.2 *core*
preview is explicitly not advertised as the completely ported private app,
and it may continue showing internal version 2.1.1 until the complete 2.2 UI
and private-source parity are separately qualified.

The workflow itself, its release contract tests and verifier are pinned by
the public-source manifest; Ubuntu public CI exercises the negative/positive
source contract. Until a new exact public CI finishes successfully **and the
owner explicitly authorizes the preview-release label event**, no new binary
is uploaded or linked as a real download. No private GitHub Actions runner,
private repository checkout, private credential, key, device access, merge,
paid resource or user-file mutation occurs. The public Draft remains separate
from protected public main and published beta.4.

## 2026-11-16 Custom distribution identity and truthful update diagnostics

An owner Windows smoke screenshot of the *published, SHA-verified* public
`custom-v2.2-core-preview-970ddcf0b271` exposed an actual production/UI
integration defect: its generated version and executable JAR still identified
as upstream `2.1.1`, and the inherited `UpdateChecker` compared that number
to **MorpheApp/morphe-desktop**, thus misleadingly offering the upstream
`2.2.0` download in a Custom 2.2 core preview. The upstream changelog button
was similarly scoped to a different product. This is a **new, unpublished**
public-source correction, not a retroactive change to already released bytes.

- The **distribution** version now uses the precise prerelease identity
  `2.2.0-core-preview.2` throughout Gradle, embedded CLI resources, JAR
  metadata and app UI. It explicitly does NOT claim full private canonical
  2.2 feature parity or silently promote the Core preview to official stable.
- `UpdateChecker` now considers **only** properly tagged, non-draft releases
  from `lxsdd/morphe-desktop-public`, with a single verified-shape ZIP asset
  hosted on the exact same repository/tag. Stable preference never receives
  prereleases; existing preview users can receive newer previews and stable
  successors. Unknown tag shapes, wrong hosts, draft and malformed API data,
  missing ZIPs and offline checks fail closed without inventing an update.
  The Custom release notes button opens the exact matching GitHub release,
  while `Herunterladen` opens its actual Custom ZIP; neither opens a different
  official Morphe Desktop installation or changelog. User-selected update
  channel preferences remain unchanged, default preview detection includes
  `-core-preview`, and existing per-version suppression remains exact.
- The owner-gated public Windows preview delivery workflow now reads the
  running distribution version **from the immutable source `gradle.properties`**
  when constructing its unique SHA-tagged release, title and filename;
  existing release tags/assets cannot be overwritten. The 404-safe tag
  preflight, complete exact-SHA public four-job CI contract, owner-label-only
  activation, single executable Windows ZIP and real asset readback all stay
  mandatory. Previous 2.2-Core preview and beta.4 remain usable fallbacks.
- The patched-app overview now names which saved records have incomplete
  app/source checks and offers an explicit **recheck** through the existing
  source refresh callback. It does not claim a saved app to be fully current
  merely because the confirmed-update count is zero. An available newer
  experimental app version is labelled **Experimental app update** instead
  of being visually mistaken for a stable patch target. Existing per-source
  signer, APK version/build-code, package identity, device boundary, and
  change-log provenance gates remain authoritative; no new sources are
  auto-enabled or trusted and no user files/devices are modified by source
  staging.
- Native synthetic tests cover custom version ordering (including historic
  public preview/beta tags), stable/experimental isolation, spoofed ZIP URLs,
  absent/duplicated assets, invalid metadata, exact release URL and snapshot
  versions, plus positive/negative experimental app badges and named unknown
  source checks. Public CI independently pins the full executable source,
  tests, resources and owner release workflow using SHA-identical manifest.

Current official Morphe Patches stable release reached **v2.3.0** on Nov 16,
with Android app-specific target compatibility distinct from a source release
version. Existing patch source configuration determines whether the new bundle
is actually loaded and whether the user's recorded per-app patches have
relevant supported updates. A public repository build cannot attest to the
owner's complete configured source list, its persisted trust, or their
private device/patch receipt history: unresolved entries must remain unknown.

This is a **Draft-only source block** until a new exact-SHA three-OS CI and
independent JAR gate succeed. No new public ZIP, private CI, merge, tag,
release or device action is authorized by implementing these corrections.

## 2026-11-16 owner GUI observation: bounded scrolling and actual patch eligibility

The owner's Windows screenshot of the 2.2-core preview exposed scrollable
history rows painting into the fixed toolbar and stale list offsets when the
filter/search/sort state changes. The fix adds `Modifier.clipToBounds()` to
both supported-app and patched-history lazy list viewports, and resets each
list's scroll index when the search, filter or sort mode changes. It does not
alter file, APK, patch, device, signer, source or update eligibility state.
Five source guard regressions plus the exact public native build are required.

An independent audit of official Morphe Patches `v2.3.0` (released on
2026-11-16 13:10:51 UTC) shows the newest supported targets per *official*
app-specific compatibility catalog:
- Reddit: newest stable `2026.40.0`; experimental `2026.46.0`.
  Owner's `2026.45.0 → 2026.46.0` therefore remains **experimental**.
- YouTube: newest stable `21.30.216`; experimental `21.45.82`,
  matching the owner's installed version. This does not preclude new
  **patch features** in the just-released bundle.
- YouTube Music: newest stable `9.30.53` (matches owner version);
  experimental `9.46.51`. New patches exist in the bundle.

The other nine apps in the owner's twelve-item history (Amazon Shopping,
CapCut, Facebook, Flightradar24, Kleinanzeigen, MEGA, Messenger, SoundCloud,
Telegram Web) have **no app-specific target in this official three-app
catalog**. Their actual status depends on configured *third-party* patch
sources and exact released bundle metadata, neither available in this audit.
It is not safe to declare these nine apps up-to-date or unsupported
globally. This is a source-level audit and must not be represented as a
successful live scan of the user's local patch source configuration.

The public Draft already has independent source changes for Custom-only
application release identity, the new `2.2.0-core-preview.2` version,
Custom release URLs, experiment-specific app-update badges, and named
incomplete checks with retry. This block leaves them intact. The previous
public ZIP remains at its original older SHA; no release, merge or private
runner is triggered by this source development.


## 2026-11-16 current patch-source runtime gate (new public source, no release)

The existing Patcher 2.4.0 Ubuntu smoke test pinned official 2.1.0,
rushiranpise 1.23.1 and riky 2.3.2. It did not cover the November 16
official **2.3.0** release nor five other configured remote sources.
An additional native regression now fetches SHA-256-pinned *published MPP*
assets for official 2.3.0, Piko 3.11.1, Froggo GitHub-latest 1.2.4,
Hoodles 1.47.0, Patched-Up 1.10.0 and AliExpress 1.0.7.
Each must load with the production multi-source classloader and expose
specific version targets in its actual runtime metadata; a missing or
partially provided set fails rather than pretending the source was checked.
Historical smoke fixtures remain unchanged. A public source CI result is
**not** proof of successful APK patching, hardware installation, user config,
or trust of a newly signed bundle.

Froggo latest is intentionally pinned to GitHub's latest marker 1.2.4
(five Facebook 573 patch definitions) despite the earlier-published,
higher-numbered 1.3.0 (eleven definitions). No automatic channel switch.
The owner's local riky 1.4.1 MPP cannot be checked in public CI.
No binaries, tags, merges, user files, devices or private runners are changed.
