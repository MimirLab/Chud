# Image parser isolation — 0.1.69

Historical0.1.69 codec checkpoint. [0.1.70](native-decoder.md) replaces its Maven codec with a pinned source build and adds pre-parse coded-image limits; the isolated worker/pixel boundary and caches remain. Old artifact/version/checksum claims below describe0.1.69.

Owner-directed security work, continued after the credential review. The goal is a useful privilege boundary with measured cost, not extra security UI or a claim that the app is release-ready.

## Boundary and implementation

Compressed images previously reached BitmapFactory and AndroidSVG under the same application identity that owns browser session storage. `ImageWorker` is now an unexported Android `isolatedProcess` service. The existing first-party reader still authorizes/fetches the exact image; only its bytes enter the worker. Account IDs, cookies, authorization headers, URLs, private paths and conversation records are not worker request fields.

```mermaid
flowchart LR
    A[First-party session and scoped source check] --> B[Image bytes in native reader]
    B -->|bounded input pipe| C[Isolated image parser]
    C -->|validated primitive pixels| D[Native bitmap and gallery cache]
```

The parent writes at most20MiB through an input pipe. Binder carries primitive request identity/length and descriptors, never a Bitmap/Bundle/serialized object. A37-byte reply header contains the protocol marker, exact request ID, worker identity/permission status, dimensions and length. The parent requires an isolated UID, distinct app UID, denied network permission, valid status, sides1..2048 and exact `width*height*4` length before creating a bitmap. It rejects truncation and trailing bytes. Pixels are big-endian unpremultiplied sRGB ARGB integers; Android performs normal bitmap quantization. It does not parse compressed image formats or codec-specific color metadata in the parent.

Both raw decoder entry points also check `Process.isIsolated()` before parsing. An accidental future direct call from the native workspace fails closed. `Process.isIsolatedUid` is available at the app's minimum API34; `isIsolated` is API28. These are platform APIs, not hardcoded UID ranges.

One request lane bounds concurrent decoding. Parent pipe I/O polls at most100ms per wait, with an8s deadline after binding; binding has a separate5s timeout. Stop is a one-way exact-request Binder transaction. The worker has an independent9s watchdog and Android reclaims the isolated process after its bound service is no longer needed. Idle destruction does not manually kill a process that may be rebinding. Cancellation/close and subsequent reconnection are tested after an actual received worker header; a binding failure is not a dispatched-stall pass. The controlled fault service tests the parent deadline, not an independently stalled production watchdog.

Pixel scratch buffers are at most128KiB for bytes and128KiB for colors in each process, rather than a second full16MiB image array. Input byte arrays, pixel scratch buffers and the AVIF direct buffer are cleared when done. XML/codec objects and canonicalization buffers still rely on normal process/GC lifetime; this is not a complete memory-erasure claim. The required bitmap, native codec allocations and existing24MiB image/2MiB thumbnail caches are separate. This is **not a whole-worker/native-heap cap**: AVIF crop/tile allocations can exceed its reported display dimensions. Isolation, deadlines and OS memory management remain necessary.

`ReplyImages.close()` cancels/releases its client and evicts visit caches. Native thread and share-preview compositions own that lifecycle. Late input cannot install a bitmap after departure or start a new load through a closed cache. Existing cache hits, source identity and gallery selection survive graph-head updates; successful cache reads do not bind or decode again. Original-file saving and provider authorization are unchanged.

## AVIF compatibility without a permission exception

Both platform BitmapFactory and ImageDecoder failed on valid AVIF inside the permissionless worker, while the original app-identity decoder succeeded. The owner's [reference runtime project Deja method](#references) had found a similar media-service dependency on Android15. Its same-UID compatibility lane is explicitly not a security sandbox. Chud instead uses the standalone `org.aomedia.avif.android:avif:1.3.0.841110fd` decoder **inside the isolated worker**. There is no app-identity fallback, extra network permission, image framework or new provider route.

The published AAR has no transitive dependencies. Its Java/JNI API and exact source snapshot were inspected; normal decoding uses one thread. Reported AVIF display dimensions are limited to16MP and sides16384 before creating a2048-side preview. The JNI helper reports crop dimensions, so this does not prove a bound on all coded/tiled allocations. Very large, HDR, ICC/wide-gamut and animated AVIF variants remain separate compatibility/resource qualifications. Current tests cover fixed8-bit opaque/alpha fixtures and embedded AVIF in a passive SVG.

AndroidSVG's failed-image path can log a complete href, including inline image bytes. After validation, bounded XML canonicalization preserves namespaces, text/entities and CDATA content, and rewrites only inline AVIF image hrefs to an internal resolver scheme. AndroidSVG otherwise tries BitmapFactory before calling its resolver, which hung on embedded AVIF in the isolated process. The restricted resolver supplies only the prevalidated inline AVIF, and throws on other unresolved image resources before that logging path. Linked resources, entities, active content, recursive/expanding references and existing structure/pixel budgets remain denied. This is not a review of every AndroidSVG/platform logging path.

The transparent AVIF comparison exposed a misleading baseline: the platform returned ARGB `803cf9ff`, while the independently decoded fixture is RGBA(30,125,207,128). The worker's normal Android premultiplied representation returns ARGB `801e7ecf`. The final test uses an uncompressed Android bitmap made from the known reference color, including its normal quantization, instead of reproducing the platform's doubled-looking alpha colors. Opaque AVIF retains the platform comparison. Host Pillow confirms the fixed fixture's decoded RGBA; no owner image is used.

## Artifact and supply-chain scope

Independent Maven retrieval and Gradle's downloaded AAR match SHA-256 `d2e3e0ac5ca2512b12527027b3bf815c54afdb3a2261855ed0f1ca8d06ab0c97`; POM `9909b13b535c17869462ef113b2d8b942c1974b0f5203c68e894ccd13b8dec39`. [Gradle verification metadata](../gradle/verification-metadata.xml) gates those bytes. A standalone fixture rejects an intentionally wrong AAR hash and accepts the expected bytes, without altering the real cache or project policy.

**This gate covers libavif only.** The explicit legacy trust expression leaves other dependencies pending audit; any new dependency needs that expression narrowed and its own reviewed checksums. Do not describe this as complete dependency verification. Maven's inspected Android artifact metadata ends at this1.3.0 build; [core upstream releases](https://github.com/AOMediaCodec/libavif/releases) are newer. Current advisory/patch and native-dependency review remain release work; a checksum is neither provenance attestation nor a vulnerability assessment.

The codec adds four ABI libraries to the universal APK; a device-specific bundle delivers its matching ABI. Measure actual artifact growth rather than counting unused ABI payloads as phone runtime code. Existing native libraries must remain byte-identical. BSD/JNI and bundled third-party notices are in `assets/licenses/libavif-LICENSE.txt`. The synthetic16x12 GIF/AVIF assets were generated with Pillow; tests add no runtime encoder dependency.

## Verification and limits

`ImageWorkerTest` covers actual production UID/permission identity, rejection in the ordinary app process, raw-frame bounds/identity/framing, valid formats/pixels, malformed input, deadline/reconnection, cancellation/close, cache departure and measured cold/warm/cache behavior. The dependency-free Java fault fixture is **test APK only**. It receives a known synthetic canary path solely for its file-denial assay; production has no path/probe RPC. The parent confirms the canary exists; the isolated fixture cannot open that exact path (permission or namespace denial) and cannot connect via raw `Os.connect` to a live loopback listener (EACCES/EPERM). Socket creation alone was an incorrect initial test assumption.

Earlier failures remain in external evidence: a Kotlin standalone fault service lacked target-APK Intrinsics, so its timeout checks did not qualify dispatched faults; a derived canary path/strict errno test was replaced with the exact known-existing path; both platform AVIF backends failed in isolation; and matching the platform's alpha output would have codified a pixel defect. Final outcomes, timings, sizes and hashes belong in probe-results.md and the external receipt. No failing intermediate log is a release pass.

The SVG failures had two distinct causes: the migrated oversized-raster test still expected an in-process IllegalArgumentException, while a worker failure is a numeric status; embedded AVIF reached AndroidSVG's built-in platform decoder before its resolver. Canonicalization plus the corrected boundary assertion resolve both. Namespace/entity/CDATA and negative cases now require a real worker identity. A speculative local transport retry was removed after it failed to address these causes. The final client performs one local decode per admission, with no retry state machine or additional provider request. A temporary exception-class/frame-only diagnostic was removed; both final normal APKs are checked for its tag/marker.

The regression suite also exposed a math-worker failure-ack race. The parent could see status1 and submit the next formula before the worker cleared its active ID, so valid input was rejected as busy. Both workers now clear a completed failure's active ID before exposing that terminal response. The math test exercises twelve immediate malformed/valid pairs without a sleep or retry. The original failing regression log remains; this is a local worker state fix, not a provider change.

These are synthetic protocol/emulator and static artifact checks, not a live account-image read, ARM phone/battery/16KiB runtime qualification, malicious-code penetration test, OS-sandbox-escape guarantee or whole-device memory-pressure guarantee. Existing userdebug DevTools limitations from0.1.68 remain. No account credential, private screen, owner payload, historical producer replay, uninstall or profile reset is test evidence.

## Cost and patch-review decision

The clean universal debug APK is59,845,594bytes and unsigned release49,895,748bytes. The compressed ZIP payload increases4,542,189bytes over0.1.68, primarily the four standalone codec ABIs (arm64:868,592bytes; x86_64:1,829,008bytes; all four:4,484,508bytes). There is no image framework or encoder dependency. The debug file itself increases only275,427bytes because cleaning also removes old incremental-packaging gaps; that smaller file delta must not conceal the new codec payload. Compare clean artifacts for future footprint decisions. Normal incremental builds remain useful for development.

On this emulator only, a1024×768 synthetic PNG takes6.14ms in the old in-process baseline,247.98ms on the first worker request,18.48ms warm median and0.0315ms for the gallery cache hit. The hit returns the same bitmap with one source load across the changed head. This is one bounded fixture run, not phone/battery/tail-latency evidence. Cold startup is paid asynchronously on an uncached preview; cached reads do not start the worker. Keep this privilege boundary and bounded memory-only caches; do not add generic broker/retry/recording layers to hide measured costs.

Patch triage found the published source snapshot uses dav1d1.5.1 and libyuv4db2af62d. The AAR reports libavif1.3.0; GitHub's compare API confirms the source revision descends from the CVE-2025-48175 fix, and [the CVE records](https://www.cve.org/CVERecord?id=CVE-2025-48175) describe versions before1.3.0. [CVE-2025-48174](https://www.cve.org/CVERecord?id=CVE-2025-48174) also describes a pre1.3.0 issue. This is not a reproducible binary attestation. Recent Chrome libyuv advisories [CVE-2026-11640](https://www.cve.org/CVERecord?id=CVE-2026-11640) and [CVE-2026-15767](https://www.cve.org/CVERecord?id=CVE-2026-15767) need source-fix/reachability mapping against the Android snapshot; their Chrome/Windows affected-version statements alone do not establish Chud exploitability or safety. **Native dependency patch/reachability review remains a release gate.** Prefer a maintained minimal decoder build if the published AAR cannot meet that gate; do not relax UID isolation for compatibility.

Final clean pinned JDK21 build105s: core task up-to-date, debug/test, full debug lint, unsigned release and release vital lint. Four completed native batches:11worker,5SVG,3gallery and9math/credential passes plus1explicit debug-environment skip. See [probe results](probe-results.md) and the external receipt for exact artifact identities. These outcomes do not complete the security audit or project.

## References applied

Complete indexed passages from the owner's **Software Engineering** library were read, with source-version checks:

- Eric S. Raymond, *The Art of Unix Programming*, `library:ce_192b02a45f2a35a27009a41f27e661a3`: separate address spaces/users and small trusted components → OS-isolated parsing and primitive parent validation.
- Ross Anderson, *Security Engineering*, `library:ce_9d5d1cae096cc9b068e5c6eecbcfdf29` and the0.1.68 references: isolation has integration/usability costs → keep gallery caches, measure startup/IPC and verify real codec dependencies.
- Michael Nygard, *Release It!*, `library:ce_8ec653546097f705f09a069351e1bff9`: least-privilege users and perishable dependencies → no same-UID compatibility exception; pin the new artifact and keep patch review explicit.
- Deja `capture.revision.96e39e8400384cd585a9131dd8fcf4b8` (reference runtime research): raw-pixel validation, cancellation/watchdog/idle lifecycle, real AVIF dependency and performance qualification. Rebuilt for Chud's memory-only source, native gallery and credential boundary; no donor code copied.
- Deja `capture.revision.55ed56c9ab28494a87b0600bf0cd9397`: use a dependency-free standalone fault service and require dispatch evidence. The first fixture repeated the known Kotlin-classpath failure; final Java/header tests correct it.

Platform/API references: [isolated Android services](https://developer.android.com/guide/topics/manifest/service-element#isolated), [Process identity](https://developer.android.com/reference/android/os/Process), [bitmap color/alpha contract](https://developer.android.com/reference/android/graphics/Bitmap#getPixels(int[],%20int,%20int,%20int,%20int,%20int,%20int)), [libavif JNI API snapshot](https://github.com/AOMediaCodec/libavif/blob/841110fd/android_jni/avifandroidjni/src/main/java/org/aomedia/avif/android/AvifDecoder.java), [AndroidSVG](https://bigbadaboom.github.io/androidsvg/).

Durable attributed image-isolation handoff: `capture.revision.4ddf75ddf056475c8b6458cdf29a23b2`.
