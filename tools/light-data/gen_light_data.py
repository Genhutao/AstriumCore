#!/usr/bin/env python3
"""Generate or check the native light metadata from the Mojang 1.21.11 server bundle."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/regigen"))
from gen_registry import load_blocks, validate_and_index

BUNDLE_SHA256 = "f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726"
SERVER_SHA256 = "ec47239a8de246335e1d54f6ac319bd35641778eb4b6a6da06372840d02fcebc"
STATE_COUNT = 29671
REGISTRY_CPP = ROOT / "native/gen/block_registry.gen.cpp"
HEADER = ROOT / "native/gen/light_data.gen.h"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def extract_states(bundle, java, scratch):
    with bundle.open("rb") as file:
        require(hashlib.file_digest(file, "sha256").hexdigest() == BUNDLE_SHA256,
                "Expected the original Mojang 1.21.11 bundled server jar")
    classpath = []
    with zipfile.ZipFile(bundle) as archive:
        for kind in ("versions", "libraries"):
            entries = archive.read(f"META-INF/{kind}.list").decode("utf-8").splitlines()
            if kind == "versions":
                require(entries == [f"{SERVER_SHA256}\t1.21.11\t1.21.11/server-1.21.11.jar"],
                        "Unexpected server bundle version entry")
            for index, line in enumerate(entries):
                digest, _, path = line.split("\t")
                file = scratch / f"{kind}-{index}.jar"
                with archive.open(f"META-INF/{kind}/{path}") as source, file.open("wb") as output:
                    shutil.copyfileobj(source, output)
                with file.open("rb") as source:
                    require(hashlib.file_digest(source, "sha256").hexdigest() == digest,
                            f"Digest mismatch in {kind}/{path}")
                classpath.append(str(file))
    extracted = scratch / "lighting.txt"
    subprocess.run([java, "-cp", os.pathsep.join(classpath),
                    str(Path(__file__).with_name("ExtractLightData.java")), str(extracted)],
                   cwd=scratch, check=True)
    states, closure = [], []
    for line in extracted.read_text(encoding="utf-8").splitlines():
        kind, *fields = line.split()
        if kind == "state":
            state_id, opacity, emission, default, *faces = map(int, fields[:-1])
            require(state_id == len(states) and len(faces) == 6, "Malformed state extraction")
            states.append((fields[-1], default, opacity | emission << 4, faces))
        else:
            require(kind == "face" and len(fields) == 1 and set(fields[0]) <= {"0", "1"},
                    "Malformed face closure extraction")
            closure.append(tuple(map(int, fields[0])))
    require(len(states) == STATE_COUNT, "Unexpected Mojang state count")
    require(len(closure) == 46 and all(len(row) == len(closure) for row in closure),
            "Unexpected Mojang face count")
    return states, closure


def check_registry(path, states):
    blocks, digest = load_blocks(path)
    cpp = REGISTRY_CPP.read_text(encoding="utf-8")
    require(f"SHA256     : {digest}" in cpp and f"kStateCount = {STATE_COUNT}u;" in cpp,
            "Registry input differs from generated native block registry")
    _, entries, _, _ = validate_and_index(blocks)
    opacity_differences, emission_differences, any_differences = 0, 0, 0
    for block in entries:
        properties = block["props"]
        for state_id in range(block["min"], block["max"] + 1):
            name, default, scalar, _ = states[state_id]
            digits = state_id - block["min"]
            assignments = []
            for prop in reversed(properties):
                digits, value = divmod(digits, prop["num_values"])
                assignments.append(f'{prop["name"]}={prop["values"][value]}')
            expected = f'Block{{minecraft:{block["name"]}}}'
            if assignments:
                expected += "[" + ",".join(sorted(assignments)) + "]"
            require(digits == 0 and expected == name and (state_id == block["default"]) == default,
                    f"Native registry disagrees with Mojang state {state_id}: {expected} vs {name}")
            opacity_diff = (scalar & 15) != block["filter"]
            emission_diff = (scalar >> 4) != block["emit"]
            opacity_differences += opacity_diff
            emission_differences += emission_diff
            any_differences += opacity_diff or emission_diff
    print(f"Registry parity: {len(entries)} blocks, {STATE_COUNT} state IDs and defaults")
    print(f"Legacy scalar differences: opacity={opacity_differences}, emission={emission_differences}, "
          f"either={any_differences}")
    return digest


def compact(states, closure):
    # Equal symmetric rows mean either face produces the same result with every other face.
    require(all(closure[i][j] == closure[j][i] for i in range(len(closure)) for j in range(len(closure))),
            "Face closure must be symmetric")
    classes = {}
    representatives = []
    for index, row in enumerate(closure):
        if row not in classes:
            classes[row] = len(classes)
            representatives.append(index)
    require(len(classes) == 26 and len(classes) <= 32, "Unexpected face class count")
    rows = [sum(row[index] << bit for bit, index in enumerate(representatives)) for row in classes]
    face_class = [classes[row] for row in closure]
    for i, row in enumerate(closure):
        for j, closes in enumerate(row):
            require((rows[face_class[i]] >> face_class[j]) & 1 == closes, "Invalid compressed closure")

    profiles = {}
    ids = []
    for _, _, scalar, faces in states:
        profile = (scalar, *(face_class[face] for face in faces))
        ids.append(profiles.setdefault(profile, len(profiles)))
    require(len(profiles) == 123 and len(profiles) <= 256, "Unexpected light profile count")
    require(ids[0] == 0 and profiles[(0, 0, 0, 0, 0, 0, 0)] == 0, "Unexpected air profile")
    unavailable = profiles[(15, 0, 0, 0, 0, 0, 0)]
    print(f"Native metadata: {len(ids)} state indices, {len(profiles)} profiles, {len(rows)} face classes, "
          f"{len(ids) + len(profiles) * 7 + len(rows) * 4} array bytes")
    return ids, profiles, rows, unavailable


def render_header(ids, profiles, rows, unavailable, registry_digest):
    lines = [
        "// Generated by tools/light-data/gen_light_data.py from Mojang server 1.21.11.",
        f"// Official bundle SHA-256: {BUNDLE_SHA256}",
        f"// Official server SHA-256: {SERVER_SHA256}",
        f"// Native registry input SHA-256: {registry_digest}",
        "#pragma once", "", "#include <cstdint>", "", "namespace mc_light_data {", "",
        "enum Direction : std::uint8_t { Down, Up, North, South, West, East };",
        f"inline constexpr std::uint32_t kStateCount = {STATE_COUNT};",
        "inline constexpr std::uint8_t kAirProfile = 0;",
        f"inline constexpr std::uint8_t kUnavailableProfile = {unavailable};", "",
        "// Profile columns are packed emission/opacity, then face classes in Direction order.",
        f"inline constexpr std::uint8_t kProfiles[{len(profiles)}][7] = {{",
    ]
    lines.extend("    {" + ", ".join(map(str, profile)) + "}," for profile in profiles)
    lines += ["};", "", "// Bit j marks full coverage by the union of face classes i and j.",
              f"inline constexpr std::uint32_t kClosedFaces[{len(rows)}] = {{"]
    for start in range(0, len(rows), 8):
        lines.append("    " + ", ".join(f"0x{row:08x}u" for row in rows[start:start + 8]) + ",")
    lines += ["};", "", "inline constexpr std::uint8_t kStateProfiles[kStateCount] = {"]
    for start in range(0, len(ids), 32):
        lines.append("    " + ", ".join(map(str, ids[start:start + 32])) + ",")
    lines += [
        "};", "",
        "constexpr std::uint8_t profile_for_state(std::uint32_t state) noexcept {",
        "    return state < kStateCount ? kStateProfiles[state] : kAirProfile;",
        "}", "", "constexpr std::uint8_t opacity(std::uint8_t profile) noexcept {",
        "    return kProfiles[profile][0] & 15u;",
        "}", "", "constexpr std::uint8_t emission(std::uint8_t profile) noexcept {",
        "    return kProfiles[profile][0] >> 4;",
        "}", "", "constexpr bool occludes(std::uint8_t source, std::uint8_t target, Direction direction) noexcept {",
        "    const auto opposite = static_cast<unsigned>(direction) ^ 1u;",
        "    return (kClosedFaces[kProfiles[source][1u + direction]] >> kProfiles[target][1u + opposite]) & 1u;",
        "}", "", "} // namespace mc_light_data", "",
    ]
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server-bundle", required=True, type=Path)
    parser.add_argument("--blocks", type=Path, default=ROOT / "reference/mcdata/blocks.json")
    parser.add_argument("--java", default="java")
    parser.add_argument("--check", action="store_true", help="compare output with the checked-in header")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="astrium-light-") as temp:
        states, closure = extract_states(args.server_bundle, args.java, Path(temp))
    digest = check_registry(args.blocks, states)
    data = render_header(*compact(states, closure), digest).encode("utf-8")
    if args.check:
        require(HEADER.read_bytes() == data, "Generated light metadata differs from the native header")
    else:
        HEADER.write_bytes(data)
    print(f"{'Verified' if args.check else 'Generated'} {HEADER.relative_to(ROOT)}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
