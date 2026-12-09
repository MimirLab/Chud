# Private research and publication

The owner's signed-in account is available for developing the ordinary first-party client. That authorization does not make its conversations, account identifiers, preferences, personal files, screenshots or developer environment public test data. This policy applies to continuing research and every app update.

## During research

- Keep the live session in the browser/app's existing private storage. Do not copy cookie databases, credentials, browser profiles or account exports into source, fixtures, documentation, build evidence or APKs.
- Retain a raw capture only when needed for a specific diagnosis. Use a deliberately private location outside the checkout and build evidence, identified by the local `CHUD_PRIVATE_ROOT` configuration. It is excluded from publication. Prefer status flags and synthetic reproduction over retaining a raw response.
- Rebuild repeatable examples with fictional text, projects, files and identities. Literal fixture UUIDs use the `00000000-` namespace. Preserve the protocol's relationships and field shapes, not the owner's values. Synthetic identifiers do not authorize live account actions.
- Keep personal paths in the local developer configuration described in [the emulator runbook](emulator.md). Public notes use environment variables and project-relative paths. A real public conversation link can still reveal the owner's activity or associate them with a conversation; omit it from research notes intended for distribution.
- Record useful methods, structural contracts and sanitized results in Deja and verification notes. Do not paste private bodies, identifiers, signed links, captures or local configuration values into those records. Manual review must consider meaning and context as well as obvious credentials.
- Preserve the emulator profile and uncertain-operation receipts. Publication cleanup must never delete an operation barrier, reset UNKNOWN into permission to send, or replay a historical producer.

## Before distributing an update or source

Run the publication audit on the actual debug/release artifacts, alongside the normal build checks. Create source distribution through its candidate-list exporter, rather than zipping the whole working directory or staging area:

```sh
source "${CHUD_DEV_ENV:-${XDG_CONFIG_HOME:-$HOME/.config}/chud/development.env}"
python3 scripts/audit-publication.py \
  --apk "$CHUD_BUILD_ROOT/outputs/app/outputs/apk/debug/app-debug.apk" \
  --apk "$CHUD_BUILD_ROOT/outputs/app/outputs/apk/release/app-release-unsigned.apk" \
  --source-archive "$CHUD_BUILD_ROOT/artifacts/publication-review/chud-source-candidate.zip"
```

The exporter uses tracked and nonignored untracked Git candidates, refuses symlinks and private/build input types, and writes a deterministic archive outside the checkout only after checks pass. Ignored owner packets, local configuration, emulator/session data, old APKs, build caches and research evidence are not source-distribution inputs. Review this candidate and its provenance before any actual publication. A zero-result scanner is not proof that an arbitrary sentence, image or encoded value is nonprivate.

`audit-publication.py` supplements the existing credential detector with personal-path, concrete-conversation-link, profile-email, fixture-identity and file-admission checks. Reports contain locations/categories, never matched private values. Scanner controls use only invented canaries. `verification/fixtures/publication-checks.py` reproduces its rejection and safe-export controls.

Public vendor binaries can contain their own build paths. The three RaTeX 0.1.16 libraries were matched byte-for-byte against an anonymously fetched Maven Central AAR. The auditor permits only those exact member hashes for the path category; changed binaries require another review. Credentials and other categories receive no exemption. This distinguishes public dependency provenance from the owner's data, without rewriting or weakening the native library.

## Cleanup reviewed in this increment

Removed developer-specific absolute paths, concrete conversation links and the private image-generation working path from publication notes. Moved the raw owner design brief outside publication inputs; the product's visual direction remains documented in the architecture and design notes. Build tools now obtain local paths from external configuration and portable defaults. Routing and other fixtures use explicitly synthetic identities.

The repository had no commits and no configured remote at review time, so there was no recorded history or configured Git publication destination in this checkout. Current source, fixtures, image-asset metadata and actual APKs were inspected. No owner credential was used as a test canary. Source/APK checks and the build receipt are retained outside the checkout as sanitized development evidence; they do not certify full release readiness or replace human content review.

Applied reference: Mark Dowd, John McDonald and Justin Schuh, *The Art of Software Security Assessment*, owner's Software Engineering library, complete version-verified 1,892-character passage `ce_085bcecbbb4ab32e1eb538997f6db71f`. Its confidentiality/logging discussion informed the review of paths, conversation references and research notes alongside credentials. The resulting controls check publication inputs, avoid echoing matched private values and test rejection with invented canaries. This is a passage application, not a whole-book review.

Sanitized durable Deja handoff: `capture.revision.885cc82785034fd689dd4fe6fdb2116c`. This records the method and its limits, not private source values or a release approval.

## Verification scope

The 0.1.72 publication set contained 347 source candidates and 570 members across the debug and unsigned-release APKs. The combined credential/privacy audit reports zero findings. Six native members across those two packages match the three reviewed public-vendor hashes. All 12 publication controls pass. A source candidate is prepared outside the checkout from the same admitted bytes; it is not published. Existing image assets and their metadata were reviewed separately from pattern scanning.

The portable build and fixture cleanup pass the pinned JDK21/wrapper build, debug/test/release assembly and lint. There are 162 JVM tests in 28 suites with no failures/errors/skips, and 15 protocol fixture suites pass. The broad Android run completed 60 cases with 57 passes and three edit-dialog reopening failures. A first synchronization change still failed two of four cases; diagnostic runs retained the failure and its synthetic semantics tree. The fixture now waits for the underlying Android window's focus after Cancel, as well as dialog-node removal. Its final four-case run passes in 42.295 seconds with all edit-text, branch and ordinary-draft assertions retained. This gives 60 distinct passing cases across the broad and focused runs, not a single clean 60-case run. Failed logs remain in the external evidence.

Both application APKs are byte-identical to the qualified 0.1.72 artifacts, including the native libraries; the test APK changes for synthetic identities and synchronization. Credential/provider authority source hashes and the original debug signer are unchanged. The emulator retains the seven known Share/Dot guard/journal paths and three supported-domain selections, and returns to MainActivity. No authenticated write, historical producer replay, profile reset or private screen capture was needed.

The external receipt under `$CHUD_BUILD_ROOT/artifacts/privacy-publication-review/` binds the candidate archive, source and APK hashes, logs and results. Full credential/storage/export review, future content review, signed release and physical-device qualification remain separate work. At that checkpoint, the broader project goal remained active with 77 requirements and 85 operation rows.
