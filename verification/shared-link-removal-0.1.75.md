# Native shared-conversation link management — 0.1.75

Settings previously listed, opened and copied shared conversation links. It now also shows the audience, removes an individual link through a native confirmation, refreshes the loaded page range and recovers interrupted removals. The ordinary Home draft survives the settings visit. Confirmation explains that removing a link stops future access through it while the original conversation and recipients' saved copies remain. This matches the behavior described in OpenAI's [sharing help](https://help.openai.com/en/articles/7925741-sharing-conversations-and-scheduled-tasks-in-chatgpt).

## Provider access and scope

The operation reuses the existing first-party session, share mutation transport and DELETE contract established in the [0.1.56 Share review](provider-contracts/reply-share-0.1.56.json). The [pinned donor comparison](donor-comparison.md) and packet SDK snapshot were consulted first. Its shared-conversation update wrapper is a useful resource reference; it does not implement this Android removal/recovery flow. No donor credential store or code was adopted, and no new provider endpoint was invented.

Before permission and again after a fresh authentication check, the owned-list read confirms the exact share UUID and reported public/workspace audience. The provider DELETE has no body and uses the existing same-origin account authority gateway. It cannot receive an arbitrary URL. An owned link can be removed without reading or unlocking its original conversation.

Removal is confirmed only when the complete owned list lacks that ID and the exact share GET reports 404/410. That GET's body is discarded. A still-owned ID remains shared; a successful or transient share read with absent membership remains unconfirmed. Authentication/access errors and malformed or incomplete listing never establish removal. Announced totals take precedence over short page size; repeated nonprogressing pages and excessive walks fail explicitly. These reads exist only to perform or check the selected operation.

## Bounded recovery

One encrypted atomic record per workspace holds the share ID, audience, operation ID, originating generation and READY/UNKNOWN phase. It contains no title, transcript, token or raw response. The existing Android Keystore cipher protects the file in no-backup storage. Confirmed and definitively refused operations clear it; it is not a completed-operation archive.

The controller binds the current workspace and generation. Permission commits UNKNOWN before dispatch and requires the same visible target. Closing before permission withholds the action. Restoring does not dispatch. A still-shared read can enable another explicit removal with a new operation ID. A READY cancellation/replacement checks the phase atomically, so an older screen cannot erase another screen's UNKNOWN operation. Listing refresh retains current content while loading the same page window, avoiding offset skips after removal.

## Verification and preserved failures

- All 164 core tests pass, including exact removal-target/audience/result validation. The new adapter suite passes 28 cases: paging, short pages with totals, incomplete/cyclic pages, account/audience changes, permission withholding, response loss, refusal and independent removal proof. The existing Share adapter passes 49 cases; the credential gateway suite passes.
- Twelve distinct new native cases pass: single dispatch, restored uncertainty, explicit reviewed retry, close/account changes before permission, read failure, refusal, journal concurrency, stale READY, native confirmation/cancellation, draft preservation, loaded-page refresh and a true 1.8 font-scale dialog. Eighteen selected regressions contribute seventeen passes plus the existing debug-OS DevTools skip. There are 29 distinct native passes and one explicit skip across the final runs.
- The initial eleven-case native run had ten passes and a 40 dp confirmation-height failure; the control now has an explicit 48 dp minimum. A separate stale-READY counterexample observed two writes when only one was allowed; the phase-conditional clear resolves it. The short-page protocol counterexample prevented an eligible removal before totals were honored.
- A density-only/configuration-only font fixture scaled the list but left the separate dialog at 1.0. The stronger text-layout assertion caught this. A detached configuration context then produced BadTokenException. The final fixture preserves the Activity through ContextThemeWrapper, applies the override before resource use and asserts the actual dialog title density is 1.8. Its focused rerun passes. The intermediate thirty-case batch's font-host failure is retained, not presented as an all-green batch.
- Final clean build/core/lint/debug/test/release packaging passes in 133 seconds. Clean packaging changed classes6.dex compared with the incremental tested package, so equivalence was rejected and the selected native cases were repeated on the clean companion. The last changes are confined to the font fixture. Native libraries, packaged notices, signing, publication inputs and emulator preservation have separate artifact receipts.

Synthetic screenshots of the production settings entry and confirmation were visually reviewed. No live account content, credentials, private screenshots or exports entered the checkout/evidence. No existing share was revoked and no historical producer was replayed for this increment. Test logs, source/artifact receipts and intermediate failures stay under `$CHUD_BUILD_ROOT/artifacts/shared-links-0.1.75/` outside the checkout.

The new Settings gesture still needs fresh authenticated and physical-device qualification. Existing controlled cleanup proves its provider route under that earlier synthetic account case, not every new UI/account condition. Response-post/scheduled-task management, bulk removal, share updates and wider ChatGPT parity remain unfinished.

## Applied library reference

The owner's Software Engineering library supplied the complete version-verified 1,971-character passage `ce_f0b105357b43114bdd716d975f902f27` from Kleppmann/Riccomini, *Designing Data-Intensive Applications*, “Uniquely identifying requests.” Its end-to-end request identity and lost-response discussion informed the operation ID, durable pre-dispatch claim and read-only recovery tests. This client does not claim provider deduplication or exactly-once execution merely because it has a local journal. No example code was copied.
