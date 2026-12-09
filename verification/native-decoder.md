# Native decoder source build and coded-image limits — 0.1.70

Build0.1.70/code71 is installed and archived. This is a qualified synthetic/local boundary increment, with the existing first-party session and isolated image-worker boundary. Full dependency, production/user-OS and physical-device release qualification remain open.

The published AVIF 1.3.0 Android package uses a cropped display size for its Java Info. A valid synthetic image has 4098×4096 coded pixels and an 18×12 clean aperture. The old worker accepts and decodes it despite Chud's stated 16MP check; the new regression deliberately fails on the archived 0.1.69 APK. This is a concrete resource-admission gap, not a demonstrated credential leak or OS escape.

The build retains the upstream JNI/Java interface and builds libavif1.4.2 with dav1d1.5.5 from exact SHA256-pinned archives. A small native patch sets coded pixel/dimension limits before container parse; libavif passes the pixel limit into dav1d. No encoder backend or optional full libyuv fast paths are enabled. The existing JNI scaler uses the upstream scalar fallback, so no new Android scaler or runtime adapter is added. **The upstream scalar libyuv helpers remain compiled** for internal scaling and related work: OFF does not mean every libyuv-derived function disappears. Final exported symbols are confined to the JNI interface; the first candidate unintentionally exported hundreds of codec/assembly symbols and prompted an explicit link export map.

No codec implementation or donor client code is copied into the checkout. The sources are ordinary licensed dependencies downloaded to external staging, with a small auditable local configuration and limits patch. Account credentials, URLs and native pixel-wire validation are unchanged. The old codec's Gradle checksum entry remains a historical/reintroduction guard; current local source builds have their own source checksums and cached artifact/recipe receipts. This is not a completed whole-project dependency-verification policy or reproducible-build attestation.

## Build setup

Use the pinned JDK21/wrapper and SDK paths from emulator.md. The Android37.0 stub JAR lives at `sdk/platforms/android-37.0/android.jar`, not `android-37/android.jar`. The existing NDK is `${CHUD_NDK}`; set `CHUD_NDK` to relocate that same revision. Never alter another project's SDK or profile to prepare Chud.

Native host tools live under `ChudBuild/native-image-tools/bin`. The prepared versions are CMake3.31.6, Meson1.9.1, Ninja1.13.0 and NASM2.16.03. They are build tools, not Android runtime dependencies. To provision an equivalent host:

```sh
python3 -m venv "$chud_stage/native-image-tools"
"$chud_stage/native-image-tools/bin/python" -m pip install cmake==3.31.6 meson==1.9.1 ninja==1.13.0
```

NASM source: `https://www.nasm.us/pub/nasm/releasebuilds/2.16.03/nasm-2.16.03.tar.xz`, SHA256 `1412a1c760bbd05db026b6c0d1657affd6631cd0a63cddb6f73cc6d4aa616148`. Verify before extracting/building; configure with `--prefix="$chud_stage/native-image-tools"`, then `make -j4` and `make install` in that public source directory outside the checkout. Compiler/toolchain provenance and patch upkeep remain part of release maintenance; exact version strings alone do not authenticate binaries.

The normal app dependency runs `scripts/build-image-codec.py`, checks all source archives before use, and writes the AAR/receipt under `ChudBuild/native-image/`. A cache hit validates the current recipe and artifact hash. Builds are serialized with a host file lock; logs and source trees remain external. `--abi x86_64` creates only a separate development candidate, never the normal all-ABI artifact. Use normal staged Gradle tasks for the app. A clean publication build still matters because incremental APKs can contain unused gaps.

## Applied review and pending evidence

The owner's Software Engineering library passage `library:ce_8ec653546097f705f09a069351e1bff9` (Nygard, *Release It!*) was read completely with source-version validation: least privilege does not remove patch maintenance for code inside an isolation boundary. Applied result: keep the isolated UID while pinning current sources, limiting parser work at the native API, and measuring compatibility/size/speed. Deja searches found no matching complete native-build/CMake/clap-repair method beyond Chud's previous isolation lesson; unrelated records were not applied.

The first CMake configuration's non-GLOBAL imported decoder target could not be updated from the libavif subdirectory. GLOBAL matches upstream's own Finddav1d contract and allowed linking. The first Java build used a nonexistent Android37 directory; the actual SDK directory is37.0. Initial hand-built fixture metadata had the wrong association-count byte; corrected BMFF offsets produce a valid image independently decoded by Pillow at its full coded dimensions. The corrected fixture and final runtime/artifact outcomes are below.

## Qualified result and measured cost

The 16,777,216-pixel coded-image cap and 16,384-side cap are set before `avifDecoderParse`. This intentionally rejects a larger coded image even when its crop is tiny. It strengthens the previous display-only check; it is not a whole-worker memory limit or full qualification of every grid/tile/HDR/animation variant. The public AV1 implementation, metadata and output allocations still need OS isolation and deadlines. No provider request, original-file operation, cache budget or native UI behavior changes.

Four completed runtime batches on the clean pre-notice APK:13worker cases in12.219s,5SVG in3.934s,3gallery in12.166s and9math/credential passes plus1explicit userdebug skip in14.508s. **30passes plus1skip across31selected cases**. The old 0.1.69 APK fails the new coded-budget assertion because it successfully decodes the valid oversized-coded/small-crop fixture. The new build rejects it with real worker-dispatch evidence; existing opaque/alpha AVIF pixels and embedded AVIF tests retain their exact comparisons. A1024×768 noisy grayscale AVIF fixture remains the exact same222,821bytes in both benchmark runs.

Final benchmark: AVIF first request290.87ms and warm median38.43ms, compared with326.39ms/31.85ms on the old build. Do not infer a cold-start improvement from those two samples; warm conversion cost rises about6.6ms on this emulator. PNG baseline5.87ms, first worker245.53ms, warm18.68ms and cache0.0243ms with one source read across a changed head. These are bounded synthetic emulator samples, not phone/battery/tail-latency evidence.

The native ARM64 library grows from868,592 to1,126,888bytes (+258,296bytes, about252KiB). All four ABI payloads together grow1,051,716bytes. No new image framework, runtime broker, JNI adapter class, account recorder or retry layer is added. The existing upstream interface remains in use. The new code is build configuration/source integrity and the pre-parse limits patch. Source trees, toolchain and build cache are host-only external staging, not phone payload.

Final notice correction: the actual dav1d1.5.5 COPYING has the2018–2025 copyright. The AAR carries it as distribution metadata, and the APK carries the exact text in the explicit license asset. Rebuilding under a distinct recipe directory produces byte-identical native libraries for all four ABIs. The final APK differs from the fully runtime-tested APK in exactly one uncompressed member: `assets/licenses/libavif-LICENSE.txt`. Every executable, resource, manifest and other member is identical; the test APK is byte-identical too. The final installed APK additionally passes the coded-budget case in0.251s. Do not count that repeated case as a32nd distinct test. `notice-only-repackage-equivalence.json` records both hashes. The installed APK readback contained only public program code, never app data/profile or an account export. The initial equivalence assertion expected an AAR metadata entry to propagate into the APK; actual member inspection showed only the explicit asset is packaged, and the assertion now requires exactly that one changed member.

Final licensed clean build202s includes the native source rebuild, debug/test, full debug lint, unsigned release and release vital lint. Core tests are up-to-date, so no new JVM run is claimed. Seven unrelated native libraries remain byte-identical to0.1.69. The four updated libraries match the source-build AAR;64bit ELF LOAD/RELRO and16KiB ZIP checks pass on debug/release. Only the intended11JNI symbols export on both inspected64bit ABIs. This is not an ARM phone or16KiB-page runtime pass.

Positive/negative source controls use an isolated clone: an intact recipe/artifact returns without any source download; a tampered AAR is not reused; corrupted source bytes fail the SHA256 gate before patch application or compilation. The real cache/project are not altered. The local receipt is a consistency check, not a signature or protection against a compromised build host/toolchain. Source pinning is not proof that a dependency is vulnerability-free.

Packaged permissions/component attributes are unchanged from0.1.69; ImageWorker/MathWorker remain unexported and isolated. Source/APK credential-pattern scan and signer checks are recorded externally. Profile, seven known historical non-replay paths and three selected app-link domains remain; MainActivity is top-resumed. No authenticated provider write, historical producer replay, credential/profile/private-payload capture, uninstall or reset occurred.

Recent Chrome libyuv advisories still require source-fix/reachability mapping for the remaining scalar helpers. Disabling optional full fast paths does not settle that question. Broader dependency/retention/lock review, runtime DevTools denial on a production/user Android image, physical ARM/16KiB runtime, color/animation and memory-pressure qualification remain open. The unsigned release is audit output; this increment is not release-security certification or completion of Chud.

Final debug APK: 60,861,518bytes, SHA256 `30ae249a6c5403441f90d1e1458d1a14ecdb997711b2241695f26fac7d0c4c44`. Unsigned release: 50,911,612bytes, SHA256 `d99866127f0fd18e5b390d3e82af9f7e349bca81174ab2df6ebdd4e20b6926b7`. Debug file grows1,015,924bytes, compressed payload1,051,265bytes over0.1.69. Final source AAR SHA256 `03bf206f9b71bd8cf6f036a15008316687e7c3e308335e62b770ede8c4b66104`. Archive `ChudBuild/artifacts/chud-0.1.70-debug.apk`; exact receipts/selectors/logs/controls under `ChudBuild/artifacts/security-0.1.70/`.

Durable attributed Deja handoff: `capture.revision.89ebcab964444c45ad6f50ca0623943b`.
