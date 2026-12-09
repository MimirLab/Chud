# CHUD — DA COBBLED CHAT SHELL

![Chud’s scrap knot. Independent parody shell for ChatGPT. ChatGPT is owned and operated by OpenAI.](docs/brand/chud-banner.svg)

**An independent, parody-themed Android shell for ChatGPT.**

[Get da latest build](#get-da-latest-build) · [Report a bug](https://github.com/MimirLab/Chud/issues/new/choose) · [Read the guide](docs/using-chud.md)

## Get da latest build

**Android 14 or newer.** [Add Chud to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.chud.android%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FMimirLab%2FChud%22%2C%22author%22%3A%22MimirLab%22%2C%22name%22%3A%22Chud%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%2C%5C%22verifyLatestTag%5C%22%3Afalse%2C%5C%22sortMethodChoice%5C%22%3A%5C%22date%5C%22%7D%22%7D) · [Browse APK releases](https://github.com/MimirLab/Chud/releases)

**Copy this update source into Obtainium or another APK updater with GitHub support:**

```text
https://github.com/MimirLab/Chud
```

**Tracks the newest published APK, including testing builds.** The Obtainium link imports those settings; it contains no pinned version. After confirming the import, open Obtainium’s **Apps** list and pull down to check for updates. Future checks use the same source.

**Already tracking Chud but missing an update?** Open Chud’s **Additional options** in Obtainium: turn **Include prereleases** on, set **Sort method** to **Release date**, and turn **Verify the 'latest' tag** off. Return to **Apps** and pull down to refresh. [Update troubleshooting](docs/using-chud.md#obtainium-updates).

For a manual install, open **Browse APK releases**, expand **Assets** on the newest release and download **Chud-\<version\>.apk**.

<p align="center"><img src="app/src/main/res/drawable-nodpi/chud_scrap_disclaimer.png" width="420" alt="DIS AIN’T CHATGPT. JUST DA DIRTY, UGLY HARNESS. OpenAI owns and runs ChatGPT. We just bolted the shell on. WAAAGH!" /></p>

Chud wraps your own signed-in ChatGPT session in a native Android workspace, with scrap-metal chrome and controls for dedicated users. OpenAI owns and operates ChatGPT, its models and its backend. Chud’s developer builds the client interface. Chud is unaffiliated with and not endorsed by OpenAI.

## More levers. More dakka.

- **Work the controls.** Pick account-available model releases, tiers and thinking effort from the composer. Keep model, effort and files with the draft while you make your next tweak.
- **Pick da right gizmo.** Choose the tools offered by your account from the composer menu. Keep that choice with your prompt, files and queued follow-up.
- **Hammer out da documents.** Open writing panels in a native reader, edit with Preview and Undo/Redo, and save changes to ChatGPT. Browse Library document versions and explicitly restore an earlier version while keeping your unsaved draft. Open current Library images and linked files in native controls.
- **Keep da dispatch straight.** Read email draft headers, edit the body, and keep its Subject and recipients intact when saving to ChatGPT. Copy or download the draft with its headers.
- **Watch da work.** Follow streamed thinking summaries, tool activity and supported nested agent updates in their own native tree. Inspect the task and available result while keeping your parent draft ready.
- **Listen while you build.** Play ChatGPT’s own Read Aloud audio through a compact deck. Expand for a tappable, draggable timeline, buffering, ±15-second skips, speed up to 3× and an audio queue. Minimize or hide the controls while da sound keeps rollin’.
- **Keep da workbench clear.** Questions wait for your tap. Open, close, hide and reopen them without losing answers. Pending operations live behind Activity, leaving your chat and composer room to breathe.
- **Keep your place.** Branch drafts, expand long prompts, queue follow-ups and recover uncertain sends through explicit delivery checks.
- **Keep da chats worth keepin’.** Save an open temporary chat to your ChatGPT history with a native action and recoverable confirmation.
- **See wot went out.** Activity’s Request details shows the submitted prompt, model, effort, files, delivery state and useful timing. Read the text received during the request in the same native view.
- **Bring da loot.** Browse reply image galleries, zoom into diagrams, read native tables and equations, and save generated files through Android’s document picker.
- **Tables stay where ya put ’em.** Choose Table or Rows for each table. Chud remembers your choice, with an app default in Appearance settings.
- **Read da old blueprints.** Open supported legacy Canvas documents in a native read-only reader, with Refresh, Copy and Download.
- **Keep the workshop close.** Projects, account Library files, plugins, history search, usage and supported Dot messages live in Chud’s native workspace.
- **Clear da scrap.** Rename, archive or delete chats in the native workspace. Review associated file cleanup before deleting; interrupted deletions keep a status check.
- **Mind da links.** See each shared conversation’s audience, copy its link or stop sharing it from native Settings. Interrupted removals offer a status check while your chat draft stays put.

<p align="center">
<img src="docs/screenshots/workspace-controls.png" width="30%" alt="Synthetic native workspace with pending operations behind Activity and a compact question offer above the composer" />
<img src="docs/screenshots/question-panel.png" width="30%" alt="Native question panel with Close, retained choices and an explicit recovery action" />
</p>

The [user guide](docs/using-chud.md) explains the available controls and their current coverage. The [requirements ledger](verification/requirements.csv) tracks the larger machine still being built, including local model assistance, routing and deeper integrations.

## Take a look inside

<p align="center">
<img src="docs/screenshots/home.png" width="30%" alt="Chud's native Home and composer" />
<img src="docs/screenshots/models.png" width="30%" alt="Native model grid and stepped effort control" />
<img src="docs/screenshots/audio.png" width="30%" alt="Native conversation and persistent Read Aloud deck" />
</p>

<p align="center">
<img src="docs/screenshots/shared-links.png" width="30%" alt="Native shared conversation management with public audience and direct Copy and Remove controls" />
<img src="docs/screenshots/shared-link-removal.png" width="30%" alt="Native confirmation for removing a shared conversation link" />
<img src="docs/screenshots/chat-deletion.png" width="30%" alt="Native chat deletion confirmation and associated file choice" />
</p>

<p align="center">
<img src="docs/screenshots/composer-tools.png" width="30%" alt="Native composer menu with account-offered tools" />
<img src="docs/screenshots/writing-editor.png" width="30%" alt="Native writing editor with formatting, Save and Undo controls" />
<img src="docs/screenshots/writing-history.png" width="30%" alt="Native historical document reader with current-version status and Restore controls" />
</p>

<p align="center"><img src="docs/screenshots/writing-email.png" width="35%" alt="Native email draft with current To, Cc, Bcc and Subject fields, plus Copy and download controls" /></p>

<p align="center">
<img src="docs/screenshots/table-settings.png" width="35%" alt="Native Appearance settings with Automatic, Table and Rows defaults and reset controls" />
<img src="docs/screenshots/canvas.png" width="35%" alt="Native read-only legacy Canvas document with Copy, Refresh and Download controls" />
<img src="docs/screenshots/request-details.png" width="25%" alt="Native Request details with readable model, effort, delivery state and submitted text" />
</p>

<p align="center">
<img src="docs/screenshots/temporary-save.png" width="38%" alt="Native Save temporary chat confirmation with a verified saved-chat action" />
</p>

Screenshots use synthetic demonstration data. Model offers and account values come from the signed-in account.

## Bolted together on purpose

The crooked plates, lime paint, scrap knot and Mek voice are Chud’s parody identity. It is a lovingly over-equipped shell around a service made by OpenAI. Chud connects directly through your own ChatGPT session. Your account supplies its available features and limits.

The parody lives in Chud’s design and writing. ChatGPT’s replies remain the service’s content. Technical documentation uses plain engineering language so humans and agents can build, troubleshoot and inspect the machinery.

## Get into da workshop

After installation, acknowledge the Mek’s scrap sign and connect your own ChatGPT account. Updates use the same release signing identity. Build and emulator instructions are in the [user and build guide](docs/using-chud.md#build-and-test).

This is an early testing project. Each release will describe what its build delivers, what changed and where feedback is most valuable. Feature updates must refresh this page and its images as the app grows.

- [Use and build Chud](docs/using-chud.md)
- [Architecture and connection](ARCHITECTURE.md)
- [Security review](verification/security.md)
- [Private research and publication](verification/privacy-publication.md)
- [Design, assets and brand identity](verification/mek-design.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)
- [Release and update procedure](verification/releases.md)

ChatGPT and OpenAI are trademarks of OpenAI. The project-wide source license is awaiting the owner’s decision. Bundled third-party software and assets retain their own licenses and notices.
