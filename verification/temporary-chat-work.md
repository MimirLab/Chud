# Temporary conversations — work after0.1.79

R65 includes a full native Temporary Chat experience and correct local retention. This increment corrects the request behavior of existing temporary conversations. New-chat controls, personalization, Save chat and the remaining draft/journal/upload policies are still in development; the request change alone does not establish full Temporary Chat parity.

## Source review

The pinned SDK e54bb7c archive has no named temporary-chat resource or typed history/personalization field in the inspected Python/Markdown/JSON sources. Its generic transport inventory remains useful; it is not proof that the API lacks the feature. Exporter350f469 has temporary compatibility references but no native creation/privacy lifecycle to adopt.

Fresh anonymous reads of first-party405789.c3fb1282ac.js and412512.4e292d75ef.js return HTTP200 and match the cached bytes. SHA256s are24b7e23d04e500ee367da63c1b575050246731797d9504977ed6459873a78635 and4a1bb72e7d02775914c2d7e9b58496ea6b6bf7aa454ceb8d5efd744ddfc2b29a. Y86X's common composer request sets `history_and_training_disabled` from its temporary state. It carries `temporary_chat_requests_personalization` independently; `is_do_not_remember` is not substituted for that choice. PP3M scopes personalization readiness/defaults to account identity and feature availability. Upload metadata includes `is_temporary_chat`, `store_in_library` and `library_persistence_mode`; ordinary Library allocation cannot simply be assumed to implement temporary uploads.

The inspected agfR source also identifies POST `/conversation/{conversation_id}/save` with `selected_leaf_id`, consuming a returned `conversation_id`. The caller removes the original history identity and refreshes the returned one, so Chud must not assume that saving always keeps the same ID. A412 precondition failure is distinct from an unknown outcome. This is a future action contract, not a claimed implemented Save feature. Its telemetry, coachmarks and extra title-generation POST are not required for the native save operation.

The current [Temporary chat help](https://help.openai.com/en/articles/8914046-temporary-chat-in-chatgpt) describes personalized and unpersonalized choices fixed before the first message, temporary history/training behavior and conversion to a regular saved chat. Product wording must follow the current behavior rather than the older assumption that all temporary chats use no existing personalization. Provider policy and account restrictions remain distinct from Chud's own storage.

## Existing follow-up correction

The bridge already observed `is_temporary_chat` for resume-token policy but omitted it from completion/steering request bodies. A new temporary-follow-up fixture fails on that original code because the required history flag is absent. The corrected request carries that flag for normal Chat/Work follow-ups, Retry variants and steering, while ordinary serialized requests still omit it. The provider's own resume helper continues to receive the temporary state and does not retain its token.

Only a temporary follow-up adds a fresh post-permission read. It requires the same conversation, explicit temporary state, nonarchived resource and original reply parent. A saved/changed conversation, missing parent, denied read or changed account prevents completion dispatch. A typed refusal preserves the draft/model and existing no-replay journal rules, with an actionable refresh message. It does not mutate remote privacy preferences or automatically resend.

The128-case turn suite passes, including Chat/Work, Retry/steering, ordinary omission, token-retention exclusion and six post-permission change/refusal cases. The first native23-case batch has22passes and the existing debug/userdebug socket-denial skip in33.885seconds. The new native case verifies unsent-draft/configuration preservation, rejected-attempt retirement and no submission when restoring. The initial normal build/core/lint passes49seconds with219core cases. These are controlled cases; no new live temporary conversation or account mutation was performed.

## Remaining integration

The full native flow must preserve the account-offered personalization choice through creation and subsequent requests, retain independent ordinary/temporary draft intent, honor temporary upload persistence, and distinguish visit-only content from necessary unfinished-operation recovery. Native Save chat must bind its exact selected branch, checkpoint any returned identity and reconcile uncertainty without guessing by equal titles/content or resending a POST. Drafts, queues, notifications, exports and completed-journal retention need explicit policy before this becomes a complete privacy-control feature. Existing unknown receipts and historical live-probe guards must remain intact.

Applied owner Software Engineering library reference: Fischer/Wang, *Grokking Streaming Systems*, complete version-verified1959-character passage `ce_a1e1a6d50711ba47a36a2e870068f062`. Its distinction between recoverable key state and disposable cached data informs preserving necessary unfinished-operation receipts while keeping optional visit content out of a new archive. Applied Deja method `capture.revision.42af13c2e9494fa29cfe0645ecfbc364` keeps reading/action authority separate from retention and explicitly leaves the broader journal/composer lifecycle unqualified.

Durable application of the existing retention method: `capture.revision.2f3456eebc3e4891b7bdb6139cf2e3bd`.
