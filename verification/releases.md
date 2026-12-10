# Releases and updates

Public repository: https://github.com/MimirLab/Chud

The first public testing release was [v0.1.73](https://github.com/MimirLab/Chud/releases/tag/v0.1.73). Use the permanent update source below or the newest published release for the current build. Later public builds retain the original release signing identity. Developer/debug installations use a different certificate; preserve their existing profiles and local data when testing a public build on a separate phone.

## Update source

The permanent GitHub source for Obtainium and other updaters with GitHub release support is:

```text
https://github.com/MimirLab/Chud
```

The README and user guide offer an Obtainium import link encoding [docs/obtainium.json](../docs/obtainium.json). It includes prereleases, sorts by release date and disables GitHub's stable-only latest-tag check. No version, release title or APK filename is pinned, so the source follows new testing and stable releases without a documentation edit. Obtainium's [deep-link documentation](https://wiki.obtainium.imranr.dev/deep_links/) defines the import format; its [GitHub source implementation](https://github.com/ImranR98/Obtainium/blob/main/lib/app_sources/github.dart) defines these release-selection settings.

Manual downloads use the [releases list](https://github.com/MimirLab/Chud/releases) and the newest release's APK asset. A version-specific asset URL is for that build only. GitHub's [latest-release endpoint](https://docs.github.com/en/rest/releases/releases#get-the-latest-release) excludes prereleases, so it is unsuitable for tracking every Chud testing build.

The initial v0.1.73 download-documentation check decoded both import links against the checked-in configuration, checked the HTTPS redirect and anonymous release discovery, and inspected rendered Markdown. That checkpoint did not test an on-device import. The later emulator check below covers the actual Obtainium import and release lookup.

## Obtainium update check — 2026-12-09

Fresh anonymous GitHub release metadata and release HTML expose v0.1.77 first, with one `Chud-0.1.77.apk` asset. The public README and guide import the same `docs/obtainium.json`: prereleases included, latest-tag verification off, release-date sorting, with no version/tag/APK-name filter. The HTTPS import handoff preserves that payload.

An official Obtainium v1.7.5 x86_64 release was installed alongside the retained Chud debug profile in the dedicated emulator. The exact public import reached Obtainium’s confirmation dialog. After confirmation, its entry initially showed **Unknown** for the latest version. A separate update check selected **v0.1.77**, **Chud-0.1.77.apk**, and the repository source. Its native Additional options showed Include prereleases checked, Verify the 'latest' tag unchecked, and Release date sorting. This verifies the updater import and live release selection; no public APK was installed over the differently signed debug app. It does not diagnose the owner’s phone settings or qualify a physical-device APK update.

Obtainium stores imported settings locally. Updating the README does not migrate an existing updater entry. Its [v1.7.5 link handler](https://github.com/ImranR98/Obtainium/blob/v1.7.5/lib/pages/home.dart) treats import and refresh as separate actions. The directory website’s [redirect implementation](https://github.com/ImranR98/apps.obtainium.imranr.dev/blob/main/src/pages/redirect.astro) accepts app/add links, and rejects a refresh link even though Obtainium itself supports it. Do not publish an HTTPS refresh button through that helper. README and guide instead give the native refresh and existing-entry repair steps.

The initial check saw stale v0.1.76 content through the research browser’s cached page. Direct, anonymous no-cache HTTP reads and actual Obtainium lookup returned v0.1.77. Neither that cached research result nor a successful desktop check proves what the phone received. The prior unpublished-development gap remains distinct from updater configuration or refresh errors. No app code, version, signing identity, existing APK or account session is changed for this documentation update.

Applied owner Software Engineering library reference: Thomas/Hunt, *The Pragmatic Programmer*, complete version-verified 1,729-character passage `ce_351c3c914ce390c052fb64224418fad9`, reread for this diagnosis. Its repeatable release procedure informed verification of the exact public import, independent live release discovery and actual updater lookup, rather than inferring delivery from a local build.

## Signing and verification

Release certificate SHA256:

```
3524ee2cd21edbb56b4f5dede59c6a3565ca4387d1ff679a74abed459fdf073a
```

Download the APK and `SHA256SUMS` from the same release. Run `sha256sum -c SHA256SUMS` in that download directory. Android SDK `apksigner verify --print-certs Chud-0.1.73.apk` checks the signature and displays the certificate digest above. APK checksums change with each build; the signing identity remains stable.

The keystore and password are private local inputs outside the checkout. Their locations are supplied through `CHUD_RELEASE_KEYSTORE` and `CHUD_RELEASE_PASSWORD_FILE` in the external developer configuration. Retain the original signing identity and back it up securely. Losing it prevents ordinary updates to installed public builds. The public certificate uses a generic Chud project subject.

## Send availability and interface polish — v0.1.83

VersionCode84 explains a blocked composer, reconciles acknowledged retries through an exact read-only result check on restore, opens Models on the configured choice and shows reply Retry only on failure. The normal sending composer drops Save draft; the audio deck drops its redundant heading and Android media metadata identifies Chud/the thread. Signed-in Home and README presentation are simplified while the acknowledged sign and service ownership credits remain. [Evidence](composer-polish-0.1.83.md) separates the controlled completed-retry counterexample, one guarded two-message production-UI check and remaining phone qualification. The original signer and permanent Obtainium source remain.

## Controllable workspace panels — v0.1.82

VersionCode83 moves operation notices into opt-in Activity, keeps questions compact with close/hide/reopen and retained answers, preserves the composer and immediate Stop, and adds compact/expanded/hidden audio presentation with tested pointer seeking. The original signer and permanent Obtainium source remain. The README/guide use reviewed synthetic captures. [Verification](workspace-controls-0.1.82.md) records62distinct passing native cases plus the known debug-OS skip across separate runs,227core cases,25provider suites and remaining physical-device qualification. Existing internal Temporary Chat creation foundations are included without a production creation control; broader creation work remains paused.

## Native Save temporary chat — v0.1.81

VersionCode82 adds native Save for an open temporary chat's selected branch, with a regular-history explanation, checkpointed returned identity, independent confirmation and native Open saved chat. Unknown results never automatically repeat Save. One guarded owned text-only different-ID conversion is independently verified; new Temporary Chat creation, upload/privacy policies and broader variants remain open. README/guide include a reviewed synthetic dialog. The original signer and permanent Obtainium source remain. [Release evidence](temporary-save-0.1.81.md) records exact controlled/live/package scope and remaining work.

## Readable request delivery and temporary follow-ups — v0.1.80

VersionCode81 adds native Request details with readable prompt, model/effort, filenames, delivery verification and useful elapsed milestones. Received text replaces raw payload/ID inspection while required source and uncertain-operation records remain internal. Existing temporary follow-ups carry the first-party history flag and recheck the exact temporary source before dispatch. This is not a complete new Temporary Chat feature. The original signer and permanent Obtainium source remain. [Release evidence and remaining qualifications](request-delivery-0.1.80.md) separate controlled tests from authenticated temporary and phone results.

## Table layouts, provider startup and legacy Canvas — v0.1.79

The0.1.79 update (code80) remembers each table's view and adds Automatic/Table/Rows defaults in Appearance. Provider preparation waits for hydrated identity before scope comparison and service creation, preserving the unknown-operation guard. Supported legacy Canvas cards open native read-only reading/Copy/export. The README/guide include reviewed synthetic settings and document captures. The original signer and permanent Obtainium source remain. [Verification and remaining qualifications](native-layout-startup-0.1.79.md) separate the controlled hydration counterexample, one emulator first Send and narrow Canvas route availability from phone and nonempty live Canvas proof.

## Native email drafts and current document media — v0.1.78

The [v0.1.78 testing build](https://github.com/MimirLab/Chud/releases/tag/v0.1.78), code79, adds native email header summaries/full reading, header-inclusive Copy/export and first body Save, plus galleries and linked-file downloads from current Library documents. The README and guide include a new reviewed synthetic email capture. Original signing and the permanent Obtainium source are retained. [Release verification](native-documents-email-0.1.78.md) separates controlled cases, one authenticated message-backed first email Save and remaining Library/metadata/header-editing/device work.

## Native documents and composer tools — v0.1.77

The v0.1.77 testing build (versionCode78) adds native writing panels, an independent Markdown editor/Preview/Undo/Redo, current Library previews/full Copy, paged version history and explicit conditional Restore. Account-advertised composer tools keep their choice with drafts and queued prompts. The README, guide and synthetic images reflect these controls. The same signing identity and permanent Obtainium source deliver the update. [Release verification](native-documents-tools-0.1.77.md) separates controlled tests, the authenticated message Save/Search checks and remaining Library/physical-device qualifications.

## Individual chat deletion — v0.1.76

The [v0.1.76 update](https://github.com/MimirLab/Chud/releases/tag/v0.1.76) adds native Delete in the reader menu, History long-press and archived list. The confirmation offers current-account file cleanup and explicit status checks for uncertainty. Target-scoped cleanup protects unrelated drafts, queued prompts and playback. VersionCode77 uses the existing public signer and permanent Obtainium source. [Implementation and verification](conversation-deletion-0.1.76.md) distinguish controlled native/provider-adapter evidence from pending fresh authenticated and physical-device results.

## Shared-link management — v0.1.75

The [v0.1.75 update](https://github.com/MimirLab/Chud/releases/tag/v0.1.75) adds native removal of individual shared conversation links from Settings, with audience labels, a confirmation, loaded-page refresh and recovery for uncertain removals. The user guide and README include new synthetic screenshots. The same release signing identity and version-independent Obtainium source carry this update. [Implementation and verification](shared-link-removal-0.1.75.md) distinguish native/protocol fixtures from future fresh account and physical-device qualification.

## Sign-in correction — v0.1.74

The [v0.1.74 update](https://github.com/MimirLab/Chud/releases/tag/v0.1.74) allows the first-party authentication callback to finish before verifying the workspace. It addresses the callback cancellation behind a fresh email/code sign-in loop in v0.1.73. The permanent Obtainium source includes this testing release and future releases. [Regression and security notes](sign-in-0.1.74.md) distinguish synthetic redirect verification from the owner's pending physical-phone sign-in confirmation.

## Repeatable update procedure

1. Update the app version and finish the feature-specific verification. Refresh README capabilities, synthetic screenshots, the guide and release notes for the behavior that ships. Keep the main page's Mek voice and technical instructions plain.
2. Build with the pinned JDK21/wrapper and prepared native toolchain using `bash scripts/staged-gradle.sh :app:clean :core:test :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :app:assembleRelease`. Keep caches, private accounts, live captures and raw research outside source publication inputs.
3. Sign the unsigned release with `bash scripts/sign-release.sh "$CHUD_BUILD_ROOT/outputs/app/outputs/apk/release/app-release-unsigned.apk" "$CHUD_BUILD_ROOT/artifacts/releases/vVERSION/Chud-VERSION.apk"`. The PKCS12 key uses the store password for its key password. Supplying the same one-line password file twice makes apksigner consume a nonexistent second line, so the helper supplies the store password once.
4. Verify signature/certificate, nondebuggable manifest, native ELF/ZIP16KiB alignment and packaged notices. Generate `SHA256SUMS` from the exact signed download. Run `scripts/audit-publication.py` on that APK and create the source candidate through its exporter. Review content and all images as well as pattern results.
5. Commit exactly the admitted source candidate files. Tag the matching commit. Create a draft GitHub release, attach the signed APK and checksum file, verify the assets, then publish it with the intended early-testing/stable designation. Keep the permanent update source and Obtainium import in the release notes. Publish increasing version codes and one universal APK per release so existing installations can update and updaters can choose the installer. Check anonymous repository/release access, verify that the update source selects the new release and download the published APK to compare its digest.
6. Record the tag, commit, APK/certificate digests, build/tests, source audit and remaining qualifications in external evidence. Keep account access and uncertain-operation receipts intact. Public issue forms support feedback; security reports use GitHub private vulnerability reporting.

An emulator installation or local APK is not a published update. Report those checkpoints separately from a tagged, published GitHub release. Verify the newest publicly discoverable APK after publication; the Obtainium source cannot deliver unpublished working-tree changes.

## Initial testing scope

The clean launch build packages dependency notice texts and the existing0.1.73 app. The retained account's credentials, raw research packets, local configuration, private signing materials and emulator/profile data are excluded from publication. Screenshots are copied only from synthetic fixture scenes and reviewed before inclusion. Source-license selection remains deferred by the owner.

Applied owner Software Engineering library reference: Thomas/Hunt, *The Pragmatic Programmer*,20th Anniversary Edition, complete version-verified1729-character passage `ce_351c3c914ce390c052fb64224418fad9`. Its repeatable build/release and version-control guidance informed the checked-in signing helper, exact-source staging, tagged artifact verification and update procedure. Android's [apksigner documentation](https://developer.android.com/tools/apksigner) and GitHub's [release documentation](https://docs.github.com/en/repositories/releasing-projects-on-github/managing-releases-in-a-repository) supplied the current tool contracts.

Release checks provide scoped evidence. The [security review](security.md), [requirements](requirements.csv) and operation ledger retain broader qualification work. This early testing release invites ongoing device/account feedback.

## Launch verification — v0.1.73

The clean pinned build passes in129s. Two fresh native batches on the clean debug companion complete five visual/first-run cases and five chat/credential cases plus the existing debug-OS DevTools skip. The signed release has application ID `app.chud.android`, versionCode74, Android minimum34 and no debuggable application flag. Signing adds only signature metadata to the unsigned release payload. Native ELF/ZIP16KiB checks and source/APK publication controls pass.13invented-canary publication cases include signing-password/PKCS12 admission rejection. Physical-device and authenticated account variants retain their separate qualifications.

The initial signing attempt read the same one-line password file twice and failed before creating a qualified download. The helper now lets the PKCS12 key use the store password and subsequent signature verification succeeds. A clean debug rebuild changed one DEX member as well as adding dependency notice assets, so prior binary equivalence was not assumed; the native checks were repeated. The exact public commit, artifact digests, source candidate and downloaded asset verification are retained outside the checkout under `$CHUD_BUILD_ROOT/artifacts/github-0.1.73/`.
