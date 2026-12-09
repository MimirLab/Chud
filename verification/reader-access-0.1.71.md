# Reader access withdrawal — 0.1.71/code72

This is a focused access-boundary fix under the owner's proportionate-security direction. A synthetic regression on installed 0.1.70 reproduced an open transcript remaining visible after its fresh graph read returned 403. Network interruption should preserve a usable view; an explicit refusal of that same resource should withdraw it.

## Implementation

- An owned, shared-conversation or shared-post refresh removes its displayed graph and pending message jump on 403, 404 or 423. The selected destination stays available for Retry. A successful new graph read restores the reader. Timeouts, network failures, 429 and server failures retain the previous view with an error.
- The automatic follower applies the same rule only to a graph read for its exact workspace, generation and current reader. A denied graph also cancels an older foreground read. Following requires a present graph, so old stream events and queued follower snapshots cannot refill an empty denied reader. Existing request serials reject an old noncancellable denial after navigation.
- A 403/404/423 from the streaming-status endpoint alone is not a graph-access decision. It becomes unavailable status and the existing saved-graph observation continues at its normal cadence. Only that graph's own denial removes it. This preserves accounts where streaming status is unavailable while ordinary reads work.
- The native composition drops the transcript, reply controls and composer while access is denied. Retry restores the independent unsent draft. The account remains signed in; other conversations, model choices, saved drafts and uncertain-operation receipts are not reset.

The change uses the existing state, request serials and follower lifecycle. It adds no dependency, store, recording framework, permission prompt or polling loop. Account headers, bridge schemas, credential storage, provider requests and mutation-grant rules are unchanged. No donor runtime or code was copied.

## Applied sources

The owner's Software Engineering library supplied Ross Anderson, *Security Engineering*, complete version-verified indexed passage `library:ce_db8f859de9ca31c5e09e7691abb30b52` (1,954 characters): controlled interfaces, least privilege, safe defaults and environmental change. Applied here by withdrawing a stale readable snapshot at the existing resource boundary, without invalidating the whole account or adding an authorization subsystem. This is a passage application, not a whole-book claim.

Deja's complete Dot reader lesson `capture.revision.e051c9472a84450580fac4d913a38d47` distinguishes transient failure from source-access loss and rejects stale visit results. Its state-transition rule was adapted to ordinary/shared readers; Dot identities, endpoints, 412 handling and its qualification counts were not transplanted. The pinned donor comparison was consulted; this fix retains Chud's existing first-party session and request contracts.

## Evidence and limits

Evidence stays outside the checkout in `ChudBuild/artifacts/security-0.1.71/`. This directory also contains the separately deferred audio-policy candidate and scope note: that candidate was not executed and is not part of this fix.

`reader-counterexample-before.txt` records the actual old-build 403 failure. `native-reader-final.txt` records an initial fixture error: integer 0 meant both success and simulated network failure. The fixture now uses nullable failure, and `native-reader-corrected-final.txt` passes all nine new native cases in 6.233s. These cover 403/404/423, shared destinations, transient failures, retry, stale noncancellable denial, late stream events, graph denial during following, unavailable-status separation and actual native controls/draft restoration. The test's first compile also incorrectly used a nonexistent `messages` property; it was corrected to `visibleMessages()`. Neither fixture correction is presented as a production failure.

The pinned JDK21 wrapper build passes core/debug/test/lint/unsigned-release tasks in 51s; core tests were up-to-date, so no new JVM count is claimed. Both APKs pass static 64-bit ELF/RELRO and 16 KiB ZIP checks. All 11 packaged native libraries match 0.1.70 byte-for-byte, as do the five credential/transport source files checked against its receipt. Release remains nondebuggable; backup/cleartext policy and permissions are unchanged. The debug-only exported Compose fixture activity is historical and absent from release; the first manifest helper incorrectly rejected it and was corrected to compare the actual debug baseline.

This is synthetic reader qualification, not a live locked-account/PIN test. It does not continuously monitor provider relock, revoke an already authorized ordinary audio player, delete deliberate exports, or implement the complete R65 retention/lock lifecycle. A later fresh successful operation can supply new access authority. Production/user-image DevTools denial, broader dependency review and physical-device qualification remain open. No live mutation, historical producer replay, credential/profile capture, uninstall or emulator reset is authorized by these tests.

Twelve existing incoming-link, live-following, branch-selection and uncertain-send recovery fixtures also pass in 25.785s, for 21 distinct native passes with no skips. The installed-r/archived build retains its signer/profile, seven known non-replay paths and three selected link domains, with MainActivity restored. Exact test/APK/source identities and the final scan are in `reader-receipt.json` outside the checkout. Durable attributed Deja application: `capture.revision.22be0737425a4421a3d9b445ec3b6060`.
