# First prompt submission report

The owner reports that many initial Sends show a small popup at the top offering Resend, and clicking Resend consistently succeeds. The exact error and affected new/existing-chat scope remain unknown; the owner does not have more wording to supply. This remains R78; a successful emulator case alone does not establish that the physical-phone report is resolved.

## Reproduced preparation race

The turn bridge waited for a provider runtime and mounted scope map, then immediately read account/user identity and created the completion service. A mounted scope with not-yet-hydrated identity became a scope mismatch, before Ready or dispatch. The new `identity-pending` fixture fails on that original code with zero completion calls where one is expected.

Preparation now waits up to25 existing500ms startup intervals for nonempty account/user identity, checks cancellation and account selection at every interval, verifies the exact requested scope hash, then constructs the service. A populated foreign identity still fails immediately. Missing identity remains a bounded failure; cancellation remains available. This is readiness waiting before permission, not automatic resubmission. The durable UNKNOWN-before-permission transition, post-permission source checks and unknown-acceptance recovery are unchanged.

The118-case turn-adapter suite passes, including delayed, permanently missing, foreign and cancelled identity cases. Applied owner Software Engineering library reference: Samek, *Practical UML Statecharts*, complete version-verified1742-character passage `ce_6ede72192e8dcaa3c703672ed4bf1061`. Its pre-dispatch event normalization and shared transitions informed treating hydration as preparation while preserving the existing common cancellation/permission path. The pinned SDK and existing first-party completion contract are retained; no donor runtime or alternate API/billing path is introduced.

## Authenticated evidence

Three fresh production transports reached Ready in3096,3764 and3277ms with permission deliberately withheld and zero dispatches. These checks were before the hydration change; they did not reproduce the owner's failure.

One distinct guarded synthetic occurrence then used the production NativeTurnSession and ordinary account default through a fresh new-chat Send. It completed on the first attempt in8783ms. A separate saved-graph read confirms the exact input and completed reply. Dispatch was observed once, no resend occurred, and the journal retired. The test runner completed15.240seconds. This qualifies one emulator first Send; it does not prove that hydration caused the owner's banner or qualify every model, project, network and phone condition.

Preserve `no_backup/chud-synthetic-first-send-probe-v1.json` as VERIFIED and its `native-first-send-probe-v1-composer` and `native-first-send-probe-v1-turns.db` records. Never rearm or replay this producer. There are now twelve counted historical guard/journal barrier paths. Its account/operation/conversation values remain app-private; only fixed classifications and timings enter external evidence. External live probe classes must be removed from normal APKs before distribution.

The first external probe compilation used a nonexistent thread messages property and failed before any producer ran; it was corrected to the existing visibleMessages projection. A separate preparation probe compile missed the nullable conversation argument. Neither compile failure is a live account failure. Details and fixed-flag evidence stay under the configured build root's `artifacts/send-first-attempt` directory.

The final clean0.1.79 build/lint/debug/test/release assembly passes146seconds, with219core cases in40suites. All23provider fixture suites pass. The selected native run has54passes and the known debug/userdebug credential socket-denial skip across55cases in122.821seconds. Native Send/configuration, READY restoration, unknown-result reopening/later typing and Settings regressions pass. The signed candidate retains the original public signer, permissions/dependencies, eleven native-library bytes and fourteen notice texts; it grows80KiB. Scoped artifact audits and publication remain separate gates.

Development after0.1.81 finds the equivalent mounted-before-hydrated assumption in the shared provider-action runtime while testing Temporary Chat options. Its delayed-identity fixture fails before the correction and passes after the bounded readiness wait. This extends the existing preparation mechanism to another adapter; it is not a new attribution of the owner's unknown phone banner. See [current development evidence](temporary-creation-work.md).
