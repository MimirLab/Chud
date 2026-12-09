#!/usr/bin/env python3
"""Link Chud's decision probe against a pinned, already-built QVAC CPU runtime."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[1]
QVAC = "bc47470138d892a45fedb037c2615cc12c54cded"
ARCHIVE_SHA = "c538dc1a88395e5a3bd623ec4acdc68485e78b12bc15fd3b2f955809093764ec"
BASE_FILE = "Ternary-Bonsai-2-9B-PQ2_0.gguf"
NDK = "27.3.13750724"


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify_models(packet, models):
    with zipfile.ZipFile(packet) as archive:
        manifest = json.loads(archive.read("contracts/MODEL-ASSET-MANIFEST.json"))
    base = next(asset for asset in manifest["base_assets"] if asset["file"] == BASE_FILE)
    verified = {}
    for asset in (base, manifest["adapter"], manifest["calibration"]):
        path = models / asset["file"]
        size = path.stat().st_size
        digest = sha256(path)
        if size != asset["bytes"] or digest != asset["sha256"]:
            raise RuntimeError(f"Model asset does not match the packet: {path.name}")
        verified[path.name] = {"bytes": size, "sha256": digest}
    calibration = json.loads((models / manifest["calibration"]["file"]).read_text())
    if calibration["temperature"] != manifest["calibration"]["temperature"]:
        raise RuntimeError("The author calibration temperature differs from the packet")
    return verified, calibration["temperature"]


def build_probe(reference, stage, platform, assets, temperature):
    engine = reference / "ai-foundation"
    source = engine / f"qvac-fabric-llm.cpp-{QVAC}-liber-kv-v3"
    directory = "host-cpu-liber-kv-v3" if platform == "host" else "x86_64-cpu-liber-kv-v3"
    build = engine / "native-build" / directory
    manifest_path = build / "build-manifest.json"
    manifest = json.loads(manifest_path.read_text())
    if manifest["revision"] != QVAC or manifest["source_archive_sha256"] != ARCHIVE_SHA:
        raise RuntimeError("The staged runtime is not the selected QVAC revision")

    source_recipe = source / "liber-source-recipe.json"
    recipe = json.loads(source_recipe.read_text())
    if recipe["archive_sha256"] != ARCHIVE_SHA:
        raise RuntimeError("The selected runtime source differs from the build manifest")
    for name, digest in recipe["postimages"].items():
        if sha256(source / name) != digest:
            raise RuntimeError(f"Staged runtime source postimage changed: {name}")

    libraries = [build / name for name in (
        "qvac/src/libllama.a", "qvac/ggml/src/libggml.a",
        "qvac/ggml/src/libggml-cpu.a", "qvac/ggml/src/libggml-base.a",
    )]
    compiler = "g++"
    platform_flags = []
    if platform == "android-x86_64":
        compiler = str(reference / "android-sdk" / "ndk" / NDK / "toolchains" / "llvm" /
                       "prebuilt" / "linux-x86_64" / "bin" / "x86_64-linux-android26-clang++")
        platform_flags = ["-static-libstdc++", "-Wl,-z,max-page-size=16384", "-llog"]

    sources = [ROOT / "native" / "local_ai" / name for name in (
        "decision_session.cpp", "decision_session.hpp", "decision_probe.cpp",
    )]
    output = stage / "native-decision" / platform
    output.mkdir(parents=True, exist_ok=True)
    binary = output / "chud-decision-probe"
    command = [compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Wpedantic",
               "-isystem", str(source / "include"), "-isystem", str(source / "ggml" / "include"),
               *(str(file) for file in sources if file.suffix == ".cpp"),
               "-Wl,--start-group", *map(str, libraries), "-Wl,--end-group",
               "-pthread", "-ldl", "-lm", *platform_flags, "-o", str(binary)]
    subprocess.run(command, check=True)
    compiler_version = subprocess.check_output([compiler, "--version"], text=True).splitlines()[0]
    receipt = {
        "platform": platform,
        "compiler": compiler_version,
        "command": command,
        "runtime_revision": QVAC,
        "runtime_manifest_sha256": sha256(manifest_path),
        "runtime_source_recipe_sha256": sha256(source_recipe),
        "static_libraries": {file.name: sha256(file) for file in libraries},
        "chud_sources": {file.name: sha256(file) for file in sources},
        "model_assets": assets,
        "temperature": temperature,
        "cache": "F16 K and V, hybrid recurrent state, no MTP",
        "binary_sha256": sha256(binary),
    }
    (output / "build-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(binary)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference", required=True, type=Path, help="Reference build directory with staged QVAC")
    parser.add_argument("--stage", required=True, type=Path, help="ChudBuild directory with staged model data")
    parser.add_argument("--packet", required=True, type=Path)
    parser.add_argument("--platform", choices=("host", "android-x86_64"), action="append", required=True)
    args = parser.parse_args()
    assets, temperature = verify_models(args.packet, args.stage / "models")
    for platform in args.platform:
        build_probe(args.reference, args.stage, platform, assets, temperature)


if __name__ == "__main__":
    main()
