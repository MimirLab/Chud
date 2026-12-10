# Using and building Chud

Development research from a signed-in account stays private. See [private research and publication](../verification/privacy-publication.md) for synthetic-fixture rules, local configuration, source/APK checks and safe source-candidate creation before distributing updates.

Chud is an independent, parody-themed native Android client for ChatGPT. OpenAI owns and operates ChatGPT and its backend. Chud’s developer provides the client interface. Chud is unaffiliated with and not endorsed by OpenAI.

## Install and update

Chud requires Android 14 or newer. [Add Chud to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.chud.android%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FMimirLab%2FChud%22%2C%22author%22%3A%22MimirLab%22%2C%22name%22%3A%22Chud%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%2C%5C%22verifyLatestTag%5C%22%3Afalse%2C%5C%22sortMethodChoice%5C%22%3A%5C%22date%5C%22%7D%22%7D), or copy this permanent source into an APK updater with GitHub release support:

```text
https://github.com/MimirLab/Chud
```

The import link applies the [version-independent configuration](obtainium.json). Confirm the import, then open Obtainium’s **Apps** list and pull down to check for updates. It follows the newest published release, whether a testing or stable build. For other updaters, include prereleases and use their newest-release option for this repository.

For a manual download, open [Chud releases](https://github.com/MimirLab/Chud/releases), expand **Assets** on the newest release and choose `Chud-<version>.apk`. Public builds keep the same signing identity for updates; [signature and checksum instructions](../verification/releases.md#signing-and-verification) are available separately.

If v0.1.73 returns to **ChatGPT sign-in is still required** after entering your email/password or code, update to v0.1.74 or newer and retry sign-in. Install the update over the existing public build to keep your local app state.

## Obtainium updates

The repository URL is a permanent update source. Each check discovers the newest eligible published APK; it does not depend on a version-specific download link. The import link configures Obtainium once. Later edits to this page do not change settings already stored on your phone.

If a newer APK is listed on [Chud releases](https://github.com/MimirLab/Chud/releases) but Obtainium stays on an older version:

1. Open **Chud → Additional options** in Obtainium. Enable **Include prereleases**, select **Release date** under **Sort method**, and disable **Verify the 'latest' tag**. Current testing builds are prereleases.
2. Return to Obtainium’s **Apps** list and pull down to refresh. Importing a configuration is separate from checking for an update; a fresh import may show **Unknown** until that check runs.
3. If the source is a single APK download or release tag, replace it with `https://github.com/MimirLab/Chud`. The setup link above can also reimport the source settings; confirm Obtainium’s overwrite prompt, then refresh. Reimporting the updater entry does not reinstall Chud.
4. Read any update-check error. If GitHub reports a rate limit, wait until the stated reset and retry. If Obtainium says **Installed / Latest**, compare its version with the newest published release.

Local development builds become updater downloads only after their APK is published. Obtainium’s automatic check schedule and Android background restrictions also affect when a new release is noticed. You can always run the manual check above. [Verification and limits](../verification/releases.md#obtainium-update-check--2026-12-09).

## First launch and workspace

A scrap-heap sign appears on first launch. Tap **RIGHT. LET’S GO.** to acknowledge it. The acknowledgement is stored locally and later launches go straight to the workspace. Older installations see it once when this notice is first introduced.

**About Chud** in Settings explains the parody identity, the client connection and OpenAI’s ownership and operation of the service. Home and the sign-in header also identify the relationship.

Chud is a native Android workspace for live ChatGPT conversations. Home has a prompt composer and recent chats. The top-left drawer groups recent chats and projects. All available project folders appear there. Expand one to see its cached chats immediately while Chud refreshes them, or select **All projects** for the project workspace. The native home and composer appear while connection data loads; you can start typing before the check completes. Chud uses its fixed Mek palette, with Android font scaling and an optional system typeface. **ChatGPT connection** checks the current session from Home. If sign-in is needed, Chud opens the provider’s authentication form and returns to the workspace after it confirms access.

Before starting a chat, use **Project**, **Files** and **Plugins** above the composer. Search or create a project, clear its selection, attach device/Library files, and choose the account plugins for a Work chat. These choices preserve the prompt and model settings. Send keeps the context selected at that moment while preparing attachments. New project creation retains an uncertain result for checking instead of creating duplicates.

**Models** opens on your configured release and tier, or the selected additional model. Opening it does not replace the saved choice with the newest release.

Tap **Expand message** beside the composer controls to edit a long draft across the screen. Model, file and microphone controls remain available; Home also keeps Project, Files and Plugins. **Done** or Back keeps your edits and selection in the compact composer. Send remains an explicit action; the normal message composer has no separate Save draft step. **Expand prompt** beneath a sent message opens a full-width reading view without changing the separate draft.

Use **Settings → App links → Open Android settings** to choose ChatGPT domains for Chud. Once selected, Android opens those links directly in the native workspace. The App links page shows Android’s current selection and refreshes when you return. You can also open a link from a message, paste it through **Open a ChatGPT link** on that page, or share its text to Chud from Android. Private conversations, linked messages, shared replies/conversations and Projects stay native. Unsupported ChatGPT destinations show an in-app status. External HTTPS links open in the device browser. Outgoing **Share** is a separate reply action.

The transcript renders Markdown, tables, code, and supported ChatGPT image attachments. Generated images share a gallery within their reply; user attachments have a separate gallery. Sandbox images and static SVG diagrams also render at their Markdown positions, including lists and tables. Image file links open the same native viewer, with Save image for the original file. Tap a thumbnail to select an image, then open the main image for swipe navigation and pinch zoom. Generated document and packet links download inside Chud and open Android’s save picker after the file is complete. Failed transfers can retry; expired provider files may remain unavailable. Open the conversation’s top-right menu to rename the chat in ChatGPT, refresh the thread, find text, move between prompts, or save your reading position. **Saved drafts** reopens previously saved snapshots from earlier reply points.

In an eligible project reply, **Add to sources** saves that response to its current ChatGPT project. The native control becomes **Remove from sources** after verification. Both preserve your draft and model/file choices. An uncertain result offers **Check sources** without sending the change again.

**Retry** is offered for a failed reply and generates another answer to the original prompt, using that reply’s available model and effort. It keeps the earlier answer as a branch and leaves your draft, cursor, model choice and files intact. Thinking and the new answer stream into the native transcript. An uncertain result offers **Check new answer** or an explicit review of the current answers; reopening the app never silently retries. An acknowledged retry is checked against its captured response identities on reopen; a confirmed finished result releases the pending state automatically. An unknown result still requires explicit recovery.

**Branch in new chat** opens a separate native draft through that reply. Send its first prompt to create the new ChatGPT conversation. The original chat, draft, cursor, model and files stay separate; Back returns to the original. Unsent branch previews stay available while Chud is running. After Send is staged, normal response recovery retains the exact branch source.

**Share** opens a native preview for **This reply** or **Conversation**, with the audience shown before creation. After Chud verifies the saved content, choose **Share link** or **Copy link**. Opening a supported shared reply also stays in Chud. An uncertain creation offers **Check link** and retains its original identity without silently creating another link. Sharing preserves the independent draft, cursor, model and files.

Tables size short columns to their contents. **Table** shows the aligned grid, with swipe and previous/next column controls for wide tables; **Rows** gives full-width labelled reading. Both keep the same links, figures, citations and math. Chud remembers each table’s explicit choice across reader visits and app restarts. **Settings → Appearance → Default table layout** offers **Automatic**, **Table** or **Rows** for tables without a saved choice. Automatic adapts to the available width. **Reset saved table layouts** removes those overrides. Temporary, restricted and unclassified conversations keep choices for the current visit only. The current table’s horizontal position survives streaming updates while it remains open.

Supported legacy Canvas results have an **Open Canvas** card. Its native read-only reader uses the current saved document and offers **Refresh Canvas**, **Copy Canvas** and **Download Canvas**. It checks again when reopened or when the app returns to the foreground. Document text and code stay native. Canvas editing, interactive previews and linked media remain in development; modern writing panels use their separate reader/editor described below. [Coverage and verification](../verification/canvas-work.md).

While a reply is running, **Queue message** saves a follow-up with its current model, effort and files. **Queued messages** opens inspection, ordering, removal and Pause/Resume controls. Messages send in order while Chud is active, after the exact preceding reply is confirmed complete. Stop pauses remaining queued messages. Later ordinary draft changes stay separate.

Inline and display LaTeX now render natively, including fractions, radicals, matrices and math in tables. Wide equations scroll horizontally. Tap a formula to inspect/copy its LaTeX; incomplete or unavailable previews retain the source. Rendering stays on the device and keeps the original reply text intact.

Web citations have native inline controls and a **Sources** sheet with primary/supporting references and source snippets. Copy reply includes readable citation labels and original source URLs. Sources stay attached to their exact reply and branch; other reference types remain separate work.

The composer’s arrow sends through the signed-in ChatGPT session and streams replies into the native transcript. Chud preserves later typing and the selected model and effort. An uncertain result offers **Check response** before another send. The current implementation permits one unresolved send at a time. The retained emulator has verified a synthetic default-model follow-up, Work new-chat/follow-up requests with explicit model and effort, and a Chat reply using a native-uploaded text file. Other attachment formats, Stop, and other accounts/workspaces still need live qualification.

**Thinking** appears after the submitted prompt during generation, with readable summaries, supported connector/tool steps and nested agent status. Groups expand in place; inspection explains the task, status and search sources. Finished work shows **Worked** and its provider-reported duration when available. The saved thread reconstructs the same activity tree. More activity variants and interactive requests remain in development.

Agent activity inspection includes explicit task instructions when reported. **Open agent thread** shows the assigned task, latest available updates and result in a native view, refreshing during active work while preserving the parent draft. This is the agent's latest work; an older activity row does not establish that the result belongs to that earlier activation. Required source identities remain internal. Agent-control messages hidden from the ordinary transcript can still supply their structured activity. Their raw bodies stay outside the reply chain.

**Your Dot** in the history drawer opens a native view of the connected workspace's recent Dot messages, attachments and pause state. Refresh keeps the current messages visible while checking for updates. Closing returns to your independent chat draft. Use its own native composer to send plain-text messages. An uncertain send offers **Check delivery**; reopening checks delivery without posting again. Task controls, calls, older history and attachment downloads are still being added.

When ChatGPT supplies a readable version of an interactive reply, Chud renders its Markdown, tables, citations and file links natively. Widget programs stay outside the rendered conversation. Interactive controls and Canvas documents still need their own native integrations.

When Send is disabled with text in the composer, a short explanation identifies what is blocking it. If it points to a pending operation, open **Activity** to check that request or explicitly cancel an unsent one.

The header’s **Activity** icon opens pending operations, delivery checks and queue controls in a bounded panel. Close it with **×**, Back or a tap outside to return to the conversation. Closing the panel does not cancel an operation or discard its recovery record. **Stop response** stays in the composer during an active reply; while typing a Work instruction, Stop and Send instruction remain separate controls.

When ChatGPT asks a question, a compact offer appears above the composer. Open it to answer, close it to continue reading or hide the offer with **×**. **Reading tools → Answer ChatGPT’s question** reopens it. Choices and typed answers stay with that request while it remains available; only **Send answer** submits them. Long questions scroll inside the panel, with Close and submission controls kept outside the scrolling body. A blocked answer explains the next step and can open **Activity** for recovery.

![Native question panel, synthetic example](screenshots/question-panel.png)

**Activity → Request details** shows the submitted prompt, requested model/effort, attached filenames and delivery confirmation. Client timing is measured from Send on this device. **Read sent message** and **Read ChatGPT message** show readable text received during that request; the conversation remains the place for its current rich reply and files. Uncertain delivery keeps its response checks. Instruction details similarly distinguishes sending from accepted instructions while the original task continues.

For an open temporary chat, **Reading tools → Save temporary chat** saves the selected branch to ChatGPT history. The dialog explains the change to a regular chat and normal account memory/training settings. After confirmation, **Open saved chat** stays inside Chud; the original unsent draft stays with its original chat. An interrupted save offers status checks and history review rather than automatically sending Save again. If ChatGPT returned a chat that Chud cannot yet confirm, **Review returned chat** opens that exact destination; explicit review can finish without claiming the original branch was verified. Starting new temporary chats and their attachment/personalization controls are still being built.

Open **Reply details** from the menu under an assistant reply to inspect its ChatGPT-reported model and thinking effort. The panel also shows the requested model and conversation default when ChatGPT returns those values.

Open **Settings** from the history drawer. **Usage** reads the signed-in workspace’s plan allowance, reset times, and credit balance. **Archived chats** opens or restores chats from your account. To archive an open chat, use its top-right menu. **Account** lets you check or restore the connection. Chud uses one fixed Mek palette. **Appearance** lets you choose Mek lettering or Android’s system typeface; text follows Android’s font scale. Native metal plates frame the workspace; conversation content stays on a flat readable surface. See [the design and asset notes](../verification/mek-design.md).

**Data controls** shows the training preferences reported by ChatGPT. The ChatGPT switch supports eligible personal accounts. **Shared links** lists shared conversations in the same workspace, opens their native snapshots, and can copy a link.

In **Settings → Data controls → Shared links**, each conversation has its audience and direct **Copy link** and **Remove link** controls. Confirm the selected link to stop future access through it. The original conversation and copies other people saved remain. Removal keeps your independent chat draft in place and refreshes the loaded pages so pagination stays aligned.

If removal is interrupted, **Review removal → Check removal** checks the original operation. Chud never automatically repeats an uncertain removal. A fresh check that the link is still shared lets you explicitly choose **Remove link** again. **Cancel unsent removal** is available when the request never received permission to dispatch. **Refresh links** retains the displayed list while checking the same loaded range. This screen currently manages conversation links; response-post and scheduled-task management remain separate work.

**Personalization** shows the memory settings reported by ChatGPT and lets you edit and save Custom instructions. **Saved memories** searches the account's saved entries in Chud and shows the reported storage usage when available.

**Search chats** in the history drawer finds titles and message text across your ChatGPT history. Open a result to go to its conversation and the matching message when ChatGPT reports one.

The composer shows the draft’s model and any reported thinking effort. Tap it to open the newest available release. The release row runs from older to newer left to right, above the Luna, Tera, Sol, and Astra grid. Tapping a release selects a model immediately, keeping the current tier when available and using its nearest available tier otherwise. Disabled tiers and releases are unavailable in the current workspace. Tap an available tier or release the effort slider to save the choice with the draft. Model changes preserve effort and attachments. Chud opens the last verified catalogue while it refreshes.

Tap the composer microphone to record. **Transcribe** sends the clip to ChatGPT and adds the editable transcript to the current draft. **Cancel dictation** discards the recording or a pending result. Each clip can run for up to four minutes.

The composer menu also lists supported tools advertised by your account, such as **Web search** or **Create image**. Select one to keep it with this draft; model, effort, files and queued follow-ups retain their independent choices. Clear the selected tool to return to automatic selection. An unavailable selection stays visible for correction and cannot silently send as automatic. Chud displays the last scoped catalogue while refreshing and rechecks eligibility before Send. Dedicated workflows for every advertised tool are still being developed.

The **attachment** menu opens Android’s photo and document pickers, the camera, a sketch pad, and the signed-in ChatGPT Library. On Home it can also open Projects. Device attachments are encrypted locally. Tap a staged attachment and choose **Upload to Library** to save a copy to ChatGPT. Send also prepares selected device files through that pipeline. The current transfer handles files up to 20 MiB. If the result is uncertain, **Check Library** looks for the same file without uploading again. **Retry transfer** can reuse a retained target and original file ID; an unknown allocation cannot silently create another file. **Add from library** saves a reference to an existing file with the draft. One native text-file upload and Chat reply have live verification; broader formats and interrupted live transfers remain open.

Sent files remain in the transcript as native attachment cards. Names, types and available sizes come from the saved message. Download checks the exact source and saves original bytes through Android's document picker. Distinct files with the same name keep their own identities. Pending messages show a disabled confirmation state, and unsupported references remain visibly unavailable. An existing native-uploaded text file has passed an original-byte download round trip; shared/expired files and broader format previews still need qualification.

Tap the speaker under an assistant reply to play ChatGPT’s own audio. The icon changes to Pause during playback. The audio deck starts as a compact strip above the composer, labelled with the playing thread. Android’s media player identifies Chud and that thread. Queue entries retain their message labels. Expand it for buffering progress, a timeline you can tap or drag forward/backward when the audio is ready, ±15-second skips and playback speed up to 3×. Minimize returns to pause/resume in the compact strip. **×** hides the deck while playback continues; **Activity → Show audio controls** brings it back. Playing a reply also reopens its controls. **Queue audio** in the reply menu adds a reply for later. Chud remembers the queue, speed, and listening position. After a restart it waits for Play, checks current access to the exact reply, then reacquires the audio if necessary. Older saved audio also requires that check; it cannot bypass an unavailable source or play offline. Android can keep playing with the screen off.

Reader/audio entries marked **For this visit** keep positions and queued audio limited to the current conversation visit. Chud uses this when temporary/restricted policy is reported or ordinary retention cannot be established. Leaving that reader discards its private audio state. Ordinary queues and checkpoints retain restart recovery. Fresh audio has no named partial cache file. Full temporary/locked support across drafts, action journals and provider unlock controls is still in development; these reader/audio protections cover the surfaces described in the security review.

**Settings → Voice** lists the voices available to your ChatGPT account. Play a provider sample, then select a voice for future Read Aloud captures. Previously saved audio replays in the voice used for its original capture.

See [Chud architecture](../ARCHITECTURE.md) for the product decisions and provider connection. The [security review](../verification/security.md) records protective boundaries, applied references, checks and remaining work. It is an evolving engineering record, not a completed independent audit.

## Writing documents

When a reply contains a writing panel, choose **Open** for its native full-screen reader. Contents jumps between headings; Copy and Download document use the displayed document. Download opens Android's save picker for a Markdown file. Current Library-backed panels refresh from their actual Library version rather than showing the original reply's obsolete preview. Copy reply obtains complete current Library text even when the inline preview is shortened.

On an eligible owned document, **Edit document** opens an independent editor with formatting, Undo/Redo and rich Preview. **Save** updates the document in ChatGPT. Refreshes and Save acknowledgments preserve later typing. If another version changes underneath an edit, **Review current** lets you choose explicitly before replacing the draft. Leaving with unsaved edits asks whether to keep editing or discard them. The ordinary chat composer remains separate.

For Library-backed documents, **Version history** shows saved versions one page at a time. Open a version to read, copy or download it. **Restore this version** confirms the selected version and loaded current version. Unsaved edits remain in the current editor; a changed backend version produces a conflict instead of an automatic retry. **Refresh current** updates that base while you keep the historical version open.

If Save or Restore is interrupted, use **Check Save** or **Check Restore**. These checks read the current state without resending the change. An unchanged version cannot confirm a Restore merely because its text already matches. A read and explicit review are required before another action when the result remains uncertain.

Email panels show the current **To** and **Subject** beside their body. **Open** shows all available **To**, **Cc**, **Bcc** and **Subject** fields; **Hide email headers** gives more room to read. Editing changes the body while preserving its headers. Headers are read-only here. Copy and Markdown download include the headers. **Save** saves the draft in ChatGPT; it does not deliver an email.

The full current Library reader also opens supported embedded sandbox images in its native gallery and downloads linked files through Android’s save picker. It checks the current document version for each asset. Missing or expired files stay unavailable; an old reply preview cannot substitute another file. Unsaved Preview and historical documents do not use current-version media authority.

Shared snapshots, Page-managed documents and raw email formats with unqualified encoded metadata remain read-only here. Legacy Canvas, header editing, broader current-document media formats and Library-document audio need further integration. Message-backed document Save and one first email body Save have authenticated synthetic round trips; Library Save/Restore/media and additional device/account policies still need live qualification. The [document notes](../verification/writing-blocks-work.md), [email](../verification/writing-email-work.md), [current media](../verification/writing-media-work.md), [history](../verification/writing-history-work.md) and [Restore](../verification/writing-restore-work.md) distinguish these conditions.

The [donor comparison](../verification/donor-comparison.md) maps the packet's SDK and Tincan source contracts to existing components and missing native integrations, with pinned revisions and explicit evidence levels.

## Build and test

Use JDK21, Android SDK37.0 and build tools36.0.0. The wrapper pins Gradle9.3.1 and its distribution checksum. Prepare the [pinned native decoder toolchain](../verification/native-decoder.md) before the first app build; its source archives and generated AAR stay outside the checkout.

```sh
bash scripts/staged-gradle.sh :core:test :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

Use the selected synthetic instrumentation classes/methods in the [emulator runbook](../verification/emulator.md) on Android14 or newer. Do not run unfiltered historical/live producer tests against the retained owner profile. The helper preserves the staged SDK/cache/debug-signing identity; a signature mismatch is not permission to uninstall or clear data. The [operation ledger](../verification/operations.csv), [requirements ledger](../verification/requirements.csv) and [probe results](../verification/probe-results.md) distinguish local fixtures, authenticated operations and remaining work.

## Delete a chat

In a conversation, open **Reading tools → Delete chat**. You can also hold a chat in History, including an expanded project, or select **Delete** under **Settings → Archived chats**. Review the confirmation before selecting **Delete chat**. This removes the conversation from the connected ChatGPT account and cannot be undone.

When your account offers associated file cleanup, the confirmation includes a checkbox. Clear it to keep uploaded/generated files. Files from other chats that you added through Library or a Space remain separate. OpenAI controls server retention and Trash; see its [deletion guidance](https://help.openai.com/en/articles/8809935-deleting-and-archiving-chats-in-chatgpt).

If the result is uncertain, use **Review deletion → Check status**. Chud never repeats the deletion automatically. A still-present result permits another explicit confirmation; an unrelated missing/access error does not prove deletion. A confirmed deletion can also need local cleanup after an interrupted app session. Queued prompts for that chat pause and its Read Aloud playback/queue entries stop; unrelated drafts and playback remain available. This account action is separate from erasing every historical local file or operation receipt.
