#!/usr/bin/env python3
"""Compare the exact answer-token scores emitted by Chud's two native probes."""

import argparse
import json
import math
from pathlib import Path
import re


HEADER = re.compile(r"^parameters=(\d+) packed_weight_bytes=(\d+) context=(\d+) threads=(\d+) temperature=([\d.]+)$")
CASE = re.compile(r"^(\S+) scale=(\d+) prompt_tokens=(\d+) seconds=(\S+) selected=(\S+)$")
OPTION = re.compile(r"^  (\S+) probability=(\S+) pooled_logit=(\S+)((?: id=\d+ logit=\S+)+)$")
TOKEN = re.compile(r" id=(\d+) logit=(\S+)")
EXPECTED = [("incident-routing", 0), ("incident-routing", 1), ("answerability", 1), ("incident-routing", 0)]


def parse(path):
    lines = path.read_text().splitlines()
    if "PASS native decision controls" not in lines:
        raise ValueError(f"Unfinished or failed probe: {path.name}")
    header = None
    cases = []
    for line in lines:
        if match := HEADER.fullmatch(line):
            if header is not None:
                raise ValueError(f"Multiple native runs in {path.name}")
            header = match.groups()
        elif match := CASE.fullmatch(line):
            name, scale, count, elapsed, selected = match.groups()
            cases.append({"name": name, "scale": int(scale), "prompt_tokens": int(count),
                          "seconds": float(elapsed), "selected": selected, "options": {}})
        elif cases and (match := OPTION.fullmatch(line)):
            code, probability, pooled, token_forms = match.groups()
            tokens = {int(identity): float(logit) for identity, logit in TOKEN.findall(token_forms)}
            if code in cases[-1]["options"]:
                raise ValueError(f"Repeated option in {path.name}")
            cases[-1]["options"][code] = {"probability": float(probability), "logit": float(pooled), "tokens": tokens}
    if header is None or [(row["name"], row["scale"]) for row in cases] != EXPECTED:
        raise ValueError(f"Missing native runs in {path.name}")
    return header, cases


def compare(host_path, android_path):
    host_header, host = parse(host_path)
    android_header, android = parse(android_path)
    if host_header != android_header:
        raise ValueError("The two runtimes reported different model or context settings")
    output = []
    for left, right in zip(host, android):
        keys = ("name", "scale", "prompt_tokens", "selected")
        if any(left[key] != right[key] for key in keys) or left["options"].keys() != right["options"].keys():
            raise ValueError(f"Inconsistent decision for {left['name']} at scale {left['scale']}")
        deltas = []
        for code, left_option in left["options"].items():
            right_option = right["options"][code]
            if left_option["tokens"].keys() != right_option["tokens"].keys():
                raise ValueError(f"Inconsistent first-token identities for {code}")
            for identity, logit in left_option["tokens"].items():
                delta = abs(logit - right_option["tokens"][identity])
                if not math.isfinite(delta):
                    raise ValueError("Non-finite score delta")
                deltas.append(delta)
        output.append({**{key: left[key] for key in keys}, "largest_raw_logit_delta": max(deltas),
                       "host_prefill_seconds": left["seconds"], "android_prefill_seconds": right["seconds"]})
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("host", type=Path)
    parser.add_argument("android", type=Path)
    args = parser.parse_args()
    print(json.dumps(compare(args.host, args.android), indent=2))


if __name__ == "__main__":
    main()
