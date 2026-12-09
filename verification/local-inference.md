# Bonsai decision runtime qualification

Chud's native decision probe uses the packet's Bonsai 2 9B PQ2_0 base, TernaryDecider decision adapter, and author calibration. The build checks the three assets against the packet's sizes and SHA-256 digests. It links Chud's probe to the staged Liber CPU build of QVAC from the reference runtime project runtime work. The output receipt records the individual static libraries, compiler, runtime source recipe, Chud sources, and executable digest.

- [Bonsai packed model and runtime support](https://huggingface.co/prism-ml/Ternary-Bonsai-2-9B-gguf)
- [TernaryDecider prompt and answer token readout](https://huggingface.co/adriandj3/TernaryDecider-v1-Decision-LoRA)

## Reproduce the build

Load the external developer configuration described in [the emulator runbook](emulator.md), or set the corresponding environment variables for this computer. Do not put its actual path values into publication notes.

```sh
chud_stage=${CHUD_BUILD_ROOT}
reference=${CHUD_REFERENCE_ROOT}
python scripts/prepare-decision-probe.py \
  --reference "$reference" --stage "$chud_stage" \
  --packet ChatGPT-Power-Client-Packet-2026-12-06.zip \
  --platform host --platform android-x86_64
```

The script emits the binaries and build receipts under `ChudBuild/native-decision`. Run either binary with the verified base path, adapter path, author temperature `1.25`, context `512`, and CPU thread count `2`. These are the controls for this probe. The current app does not use the probe to make routing decisions.

## Checks

The runner opens one base, one adapter, and one context. It clears attention and recurrent memory before each prefill and explicitly applies scale 0 or 1. It checks that each declared answer form round-trips as one tokenizer token, pools the first answer logits for each option, and normalizes the calibrated scores across those options. Nothing is sampled or sent to a service.

The Linux CPU check selected the expected outcomes in both fictional decisions. Turning on the adapter changed the incident fixture's answer logits by up to 2.982. After the second decision, turning it off restored the first base fixture's logits with zero difference. The mapped model contained 8,953,803,264 parameters. At 512 tokens, the runtime reported 16 MiB for the F16 attention cache and 50.25 MiB for hybrid recurrent state. Peak child-process RSS was 2,808,236 KiB. Prefill took 50 to 88 seconds per case on this host during the run.

The Android 36 x86_64 CPU probe verified the staged file digests and repeated all four evaluations. Both platforms selected the same answers, used the same first-answer token IDs, and matched every reported raw answer logit exactly. Turning off the adapter on Android also reproduced the initial base scores exactly. Prefill took 39 to 61 seconds per case on the emulator, with a sampled process RSS high-water mark of 2,836,956 KiB.

```sh
python scripts/compare-decision-probes.py \
  "$chud_stage/evidence/local-decision-host.txt" \
  "$chud_stage/evidence/local-decision-android.txt"
```

The emulator reported a System UI ANR during the foreground check with both processes active. This run establishes CPU score parity for the fixtures. It leaves foreground responsiveness and physical-device performance unqualified.

The author temperature applies to the generic decision scores. Chud-specific routing accuracy, the KVarN profile, Pixel performance, and the private Android service require separate checks.

DejaVu qualification record `capture.revision.6ac70e4e57ef48dab871233b6edcf030` preserves the runtime conditions and results.
