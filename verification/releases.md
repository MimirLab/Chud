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

The download-documentation check decodes both import links and compares them with the checked-in configuration, checks the HTTPS import redirect and confirms anonymous release discovery selects the published v0.1.73 APK with prereleases included. Rendered Markdown is checked for the copyable source and working import hyperlink. This qualifies the documented configuration and current release discovery; an on-device Obtainium import remains separate. No app binary changes are involved.

## Signing and verification

Release certificate SHA256:

```
3524ee2cd21edbb56b4f5dede59c6a3565ca4387d1ff679a74abed459fdf073a
```

Download the APK and `SHA256SUMS` from the same release. Run `sha256sum -c SHA256SUMS` in that download directory. Android SDK `apksigner verify --print-certs Chud-0.1.73.apk` checks the signature and displays the certificate digest above. APK checksums change with each build; the signing identity remains stable.

The keystore and password are private local inputs outside the checkout. Their locations are supplied through `CHUD_RELEASE_KEYSTORE` and `CHUD_RELEASE_PASSWORD_FILE` in the external developer configuration. Retain the original signing identity and back it up securely. Losing it prevents ordinary updates to installed public builds. The public certificate uses a generic Chud project subject.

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
