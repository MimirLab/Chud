# Native legacy Canvas documents

Included in the0.1.79 release candidate. This is one part of R08, distinct from modern writing blocks, Library documents, Pages and interactive previews.

## Source and design

The pinned SDK e54bb7c has no Canvas/textdoc resource. The pinned exporter350f469 preserves create/update/comment receipts and reconstructs selected-branch documents from tool edits. That mechanism is useful for source identity, but replay can miss hand edits and requires compatible Python regular expressions. Chud retains its complete branch graph and rebuilds typed call/receipt identity; it does not copy hidden tool bodies into ordinary replies or implement a speculative replay engine.

An additional MIT source lead, [popvarachat/chatgpt-continuity-manager at2334b7722b8150adda1db4b21784e3fca07e57ad](https://github.com/popvarachat/chatgpt-continuity-manager/blob/2334b7722b8150adda1db4b21784e3fca07e57ad/chatgpt-conversation-handoff-exporter.user.js), identifies GET `/backend-api/conversation/{conversation_id}/textdocs` and consumes document `id` and `content`. Its source SHA256 is0cc17ab720c542ece719d4651f0374b870e2d2e94f1e402e36d87e7019c06892. The donor was read as public source, never installed, run or given credentials. Chud rejects its loose wrapper/default-content coercions, header harvesting, raw export and inventory behavior. Only the scoped canonical-read lead is reused.

Applied owner Software Engineering library reference: Katya Gorshkova, *Kafka for Architects*, complete version-verified1924-character passage `ce_e4d94abf924538bb5847585727649000`. Delta reconstruction requires ordered complete history; a current snapshot avoids that dependency. This informed canonical current reads and a single visit-only body, rather than a new event archive or regex compatibility layer. Deja source method `capture.revision.ba2272d32e5c42b3b67c2d964780242e` was read completely before applying that recommendation.

## Native behavior and authority

A matching successful canmore create/update/comment call and direct-child receipt in the complete selected ancestry supplies one typed Canvas target. Source message IDs, node IDs, document ID, consumed receipt fields and source fingerprint remain internal. Shared snapshots do not authorize owned-resource reads. Cards sit alongside the relevant turn without making the hidden call or receipt an ordinary reply with Copy/Read Aloud/Retry controls.

Opening a card uses the existing separate short-lived document-read transport. Fresh selected-ancestry qualification runs before and after the canonical GET, then session identity is checked again. Only a single exact document match is admitted; absent/duplicate sources fail closed. Same-origin credentials remain in the provider context. The JSON stream is limited to32MiB before parsing, selected UTF-8 content to16MiB. Other documents, comments and extension metadata are discarded in the page. The known body digest can suppress retransmission to Android, but does not reduce this provider endpoint's aggregate transfer.

Native reading uses existing Markdown, tables, code display, selection, Copy and explicit original UTF-8 download through the unlinked capture and document picker. Code stays literal. Refresh occurs on visit, foreground return, changed source or explicit action. There is no periodic full-document-list poller or durable body cache. Access/source denial withdraws the body and actions; a transient failure labels the retained last observation. Old reads and errors cannot replace another visit. Leaving the source branch closes its reader.

Canvas editing, version browsing, current media resolution, speech and interactive execution remain open. An unavailable sandbox asset stays an in-app unavailable action; it never borrows old message file authority or opens the ChatGPT website externally.

## Evidence so far

A read-only authenticated probe reused one exact previously verified synthetic conversation. The route returned HTTP200, application/json and an empty root array. No new prompt or mutation occurred. This qualifies route availability and that root shape only; it does not qualify a nonempty live Canvas record or body.

The219-case core run passes. The new45-case adapter fixture covers exact branch/call/receipt/source checks, canonical content differing from old tool text, changed account/source, missing/duplicate records, typed fields, cancellation, UTF-8 failures, the selected-body limit and pre-parse aggregate-stream cancellation. The initial abort-code assertion expected0 while Node reports20; only that assertion changed.

The first seven-case native run has six passes and one ambiguous fixture row selector: the closed drawer and Home both contain the same title. The corrected selector requires the on-screen row. All seven Canvas cases pass in the final clean-package55-case selection, alongside layout/document/journal/credential/navigation/send regressions. That selection has54passes and the known debug/userdebug WebView socket-denial skip in122.821seconds. Copy/export preserves the complete canonical body; denied reads withdraw actions; large-font density is asserted in the actual Dialog; changing the selected source closes its reader. No private screen was captured. The reviewed Canvas image is a synthetic fixture only. External read probe code and detailed logs stay under the configured build root's `artifacts/canvas-research` and `artifacts/send-first-attempt` directories.
