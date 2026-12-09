# Sign-in callback correction — 0.1.74

The owner reported that a fresh email/password or code sign-in on the public v0.1.73 APK completed credential entry, then returned to **ChatGPT sign-in is still required** and repeated. No credential, callback URL, private screenshot or account payload was collected to diagnose this report.

## Cause and correction

The visible sign-in WebView allowed `/auth` and `/auth/*`, plus the exact provider authentication hosts. Its navigation gate treated `/api/auth/callback/openai` as a workspace destination: it cancelled that navigation and checked the session immediately. The callback response never had a chance to complete authentication. A previously signed-in development profile could succeed without exercising this fresh-session boundary.

The route classifier now admits the exact HTTPS first-party `/api/auth/callback` route and its children as authentication navigation. Existing host/authority and decoded traversal checks still apply. This does not admit other API pages such as `/api/auth/session`, account data endpoints, lookalike domains, user-info URLs or HTTP destinations to the visible form. The subsequent workspace navigation still hides the form and requires a verified authenticated workspace before returning success.

The existing WebView navigation client is extracted into `ProviderSignInWebViewClient` so the regression uses the production callbacks, rather than a copied navigation policy. Page failure, renderer loss, external-identity handling and cancellation retain their prior behavior. No new credential storage, token transfer, browser profile, permission, dependency, network retry loop or provider request template is introduced. Session cookies and authorization parameters remain inside the ordinary first-party WebView profile.

## Verification

- The new core callback regression fails against v0.1.73's classifier. With the correction, all 163 core tests pass, including exact callback admission and rejection of other API routes, malformed authorities and traversal.
- `ProviderSignInRedirectTest#callbackDocumentCompletesBeforeNativeSessionVerification` runs a real WebView with the production navigation client. Every resource receives synthetic HTML through interception. The synthetic login redirects to the callback, whose script sets a visit-only session-storage marker and navigates home. The native return checks that marker and verifies exactly one callback load and one session-check signal. No provider request, account read, cookie mutation, real code/state parameter or private capture is involved. This verifies callback execution and return ordering, not an actual provider cookie exchange.
- The eight-case native batch includes that redirect test, `ProviderCredentialSecurityTest` and `NativeIncomingNavigationTest`: seven pass and the existing debug-OS DevTools case is explicitly skipped. The pinned clean build, lint, debug/test packaging and unsigned release complete in 140 seconds. Runtime code has no added dependency.
- The dedicated emulator is updated with `adb install -r` only after comparing debug signing certificates. Seven historical operation guard/journal paths and three selected ChatGPT domains remain present. The public APK keeps its separate release signing identity; no account reset, uninstall or profile copy is used.

Build, pre-fix failure, native results, publication/signing checks and source/artifact receipts are retained outside the checkout under `$CHUD_BUILD_ROOT/artifacts/sign-in-0.1.74/`. The user-facing guide explains how to update over the existing public installation. Actual fresh sign-in on the owner's phone, other identity methods, session renewal and other workspaces retain their separate qualification requirements. Existing retained-session observations do not establish those results.

## Applied references

The owner's Software Engineering library supplied the complete version-verified 1,991-character passage `ce_6e8c48d01d272fa4bb31970a537f163c` from *Android Programming: The Big Nerd Ranch Guide*, second edition, chapter 28. Its distinction between WebView navigation handling and browser chrome informed the shared navigation client and redirect regression. Android's current [WebViewClient reference](https://developer.android.com/reference/android/webkit/WebViewClient#shouldOverrideUrlLoading(android.webkit.WebView,%20android.webkit.WebResourceRequest)) confirms that returning `true` aborts the navigation, while returning `false` allows it to continue. No example code was copied.

The [pinned donor comparison](donor-comparison.md) keeps authentication mechanisms distinct. Chud retains its first-party browser session and scoped native reads. Adopting a donor token file, OAuth product flow or credential transfer would not correct this cancelled website callback and is unnecessary for this fix.
