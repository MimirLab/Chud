# Credential leakage review — 0.1.68

Owner-directed review, 2026-12-08. This is a bounded implementation and artifact review, not a penetration test or completed security assessment. See [the broader review](security.md) for retention, lock lifecycle and remaining release/dependency work.

## Authority and threat boundaries

The ordinary signed-in first-party browser session remains the authority. Passwords, cookies, access tokens, integrity material and signed transfer locations are not native credentials or project inputs. Chud does not copy the owner's Firefox profile, harvest credentials, invent an API-key fallback or export a credential file. Browser-managed session storage remains in Android's app sandbox with backups excluded; this pass does not independently encrypt Chromium's cookie database.

The reviewed leak paths are account headers reaching a wrong origin, page console output reaching diagnostics, credentials in screen/recents captures, and accidental publication of keys/tokens in source or an APK. Mutation permission, exact workspace/generation/source identity and uncertain-operation recovery remain separate requirements.

## Changes and evidence

| ID | Protection and implementation | Evidence and limit |
| --- | --- | --- |
| CRED-01 | All direct account fetches in `conversation-source.js` use `accountFetch`. The normalized URL must have the exact HTTPS ChatGPT origin, no user information and no fragment. Credentials, cache, redirect and referrer policy are imposed after caller options. | `credential-boundary-adapter.cjs` tries foreign/protocol-relative/lookalike/userinfo/port/HTTP/file/data/fragment targets and observes zero dispatches. It also tries overriding policy. Whole-operation fixtures use the same gateway. This is defense in depth for resolver changes; previous concrete media resolvers already checked destinations. |
| CRED-02 | External image/file/upload requests use `storageFetch`: cookies omitted, redirects rejected, referrer omitted, only narrow content/storage headers accepted. Authorization, workspace, device, Cookie and arbitrary API-key headers are refused before fetch. The same-origin Estuary proxy keeps its authenticated path. | Canary header denials and successful content-header transfer; existing owned/shared image, generated-file, posted-attachment, direct/regional/proxy upload and processing fixtures. This does not replace feature-specific destination validation or fresh source checks. Signed URLs and resumable slots stay in the browser transport/its bounded browser journal. |
| CRED-03 | One `createProviderWebView` factory serves reads, turns and visible sign-in. JavaScript, DOM storage and the normal cookie profile remain usable; file/content access, mixed content and third-party cookies are explicitly disabled; Safe Browsing is enabled. Its console client consumes provider strings without logging them. | Emulator positive control logs a unique synthetic marker with the default client. The production client suppresses its marker while JavaScript still works. The test filters logcat by its random marker before collection. Actual WebView settings are checked. The Safe Browsing setting does not prove service availability on every AOSP/OEM image. |
| CRED-04 | The credential activity sets `FLAG_SECURE` and disables recents screenshots before content creation. Native workspace capture behavior is unchanged. | Synthetic flag-level test preserves unrelated flags; packaged manifest confirms sign-in unexported. This is not a physical/OEM capture or overlay-attack test. Autofill/password managers, keyboard and accessibility are not disabled. |
| CRED-05 | Every factory requests debugging disabled after construction, before provider page loading. Turn readiness also requires the exact current view and document URL. | Source audit covers all three paths. Packaged release is nondebuggable. **Runtime DevTools denial is not qualified on the retained userdebug emulator**, as explained below. |
| CRED-06 | `audit-credential-artifacts.py` scans publication-candidate source and uncompressed APK members for high-confidence private-key, JWT, GitHub-token, OpenAI-key and provider-session-cookie patterns, plus packaged keystores. It prints locations/categories, never values. Owner archives and `.env` inputs are excluded from publication candidates. | Final debug/release scan has no findings. A temporary synthetic-token APK produces exit 1 without emitting its canary. This is not arbitrary-PII/encoded-secret detection or dependency attestation. Ignored local files are not source scan targets; APK members are scanned independently. |

The complete session operation is also tested with unexpected credential fields and an exception containing a synthetic canary. Only the opaque scope/empty session projection, or numeric error, reaches the native port. Intentional user conversation text that discusses credentials is not indiscriminately redacted. No owner credential was a test canary.

## DevTools limit and the rejected diagnosis

The initial socket-denial test failed. Moving the opt-out after construction and adding a bounded wait did not close the socket either: constructor ordering is **not an established cause or verified fix** for that observation. Both failing logs remain alongside the qualified results.

The emulator reports `ro.debuggable=1`, `userdebug`, WebView `com.android.webview` 133.0.6943.137. Chromium can ignore the public opt-out on debug Android builds. [Its current implementation](https://chromium.googlesource.com/chromium/src/+/930491ddf198e351de441a69f5555b9db5141863/android_webview/glue/java/src/com/android/webview/chromium/SharedStatics.java#160) also documents the debug-Android/app exception; [Android's reference](https://developer.android.com/reference/android/webkit/WebView#setWebContentsDebuggingEnabled(boolean)) describes the debuggable-app default. These sources and the observed socket establish an environment limit, not runtime denial on a production/user image.

The socket-denial case explicitly skips on debug OS/app builds. A skip is a qualification gap, never a security pass. Its positive control and denial assertion remain for eligible release/user environments. Four other credential cases pass here. Release manifest auditing is separate: nondebuggable, no Compose fixture activity, only MainActivity exported without a permission guard. AndroidX ProfileInstallReceiver is exported with `android.permission.DUMP`; sign-in, media/math services and FileProvider remain unexported.

Do not patch WebView internals, clear/copy the profile, or disable development facilities to manufacture a pass. Runtime denial still needs a nondebuggable APK on a production/user Android image. Debug/authorized-ADB/root environments cannot guarantee credential isolation against their operator. Screen flags likewise do not protect against a compromised OS or trusted credential-reading input/accessibility service.

## Software Engineering library applied

Complete indexed passages were read with current source-version checks; these are not claims to have read each whole book.

| Reference | Exact passage | Applied result |
| --- | --- | --- |
| Ross Anderson, *Security Engineering*, ISBN 9781119642787 | `library:ce_db8f859de9ca31c5e09e7691abb30b52`: controlled interfaces, least privilege, safe defaults, environmental creep | Separate authority gateways, shared WebView policy and deny-before-dispatch tests. Record the debug-environment exception instead of assuming the API proves denial. |
| Anderson, *Security Engineering* | `library:ce_c65e9e224d94c7d22ebbefcac42b5d13`: small reference monitor/TCB and information flow | Credentials stay inside browser authority; native session/error canaries verify the narrow projection. |
| Dowd, McDonald and Schuh, *The Art of Software Security Assessment* | `library:ce_085bcecbbb4ab32e1eb538997f6db71f`: confidentiality risks in logs | Consume console output at its sink; filter synthetic logs before collection. |
| Phillips et al., *Android Programming: The Big Nerd Ranch Guide*, 2nd ed. | `library:ce_4f107b98757f044eaaa3e89fabefa1e5`: conservative web/native interfaces and remote debugging | Retain exact-origin ports and no `addJavascriptInterface`. Check older advice against current [Android security guidance](https://developer.android.com/security/fraud-prevention/activities) and observed WebView behavior. |

The [donor comparison](donor-comparison.md) remains controlling for resource contracts. Retain ordinary browser-session authority and useful central-transport separation; do not adopt a donor credential file, replace provider integrity or transplant code. This pass adds no provider route, request schema, remote retry or account read.

## Reproduction and remaining work

Use the pinned JDK/wrapper/runbook. Build `:core:test :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :app:assembleRelease`. Run all 15 `verification/fixtures/*.cjs` scripts from the checkout root with `node --experimental-vm-modules`. Run `ProviderCredentialSecurityTest`; its debug-environment skip must remain visible. External selectors identify the encryption/source-scope regressions. Use APK Analyzer on the packaged manifest, not just source declarations.

Run `python scripts/audit-credential-artifacts.py --apk <debug-apk> --apk <release-apk>` before publication. Zero findings means only the stated pattern check. Full payloads, cookie databases, credentials, private screenshots and provider request/response logs stay out of evidence.

No uninstall, profile reset, key rotation, live Send, historical producer replay or credential harvest occurred. Existing encrypted stores, backup exclusions, narrow camera grants, sensitive clipboard marking and fresh file/audio checks remain. Temporary/restricted composer/journal/discovery retention, active relock, dependency review, physical-device checks and runtime release DevTools denial remain open. The unsigned release artifact is audit output, not a published/production-signed release.

Durable attributed Deja handoff: `capture.revision.86e52a0c8b24424c95b492b748eb55f7`.
