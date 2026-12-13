# Offline flat-world preparation

The CLI prepares a new world directory from an offline Minecraft Java 1.21.11 snapshot. It runs the official server on a temporary copy, then imports only explicitly selected terrain records and their safe companions. The normal Astrium startup path has no dependency on this tool.

## Inputs and scope

- Python 3.11 or later, Java 21 or later, and the [official Minecraft 1.21.11 server jar](https://piston-data.mojang.com/v1/objects/64bb6d763bed0a9f1d632ec347938594144943ed/server.jar). The CLI verifies the bytes of its staged jar against the pinned SHA-256 before starting Java. `--accept-eula` explicitly accepts the [Minecraft EULA](https://aka.ms/MinecraftEULA) for a generation run.
- A separate offline source snapshot with no `session.lock`, symlinks, or junctions. Keep it and all command inputs offline and unchanged throughout the operation. `snapshot --source SOURCE` prints the full relative-file SHA-256 manifest for `--source-manifest`. Store that manifest outside the source directory.
- For existing partial chunks, supply `--pristine-manifest` from an independently trusted, pre-edit snapshot. It must match the entire source, including metadata and generation neighbors. A freshly computed manifest proves the bytes are stable. The operator supplies the prior lineage. Partial targets also need a supported pre-features status, zero update and inhabited times, and no existing entity/POI records or unresolved update data. An existing `full` target is preserved and reported. An absent terrain slot can be generated when its absence is verified and it has no companion or external sidecar.
- Use `--targets TARGETS.json` for 1–256 `[x,z]` or `[x,z,expected_source_status]` rows, or `--chunk-range MIN_X MIN_Z MAX_X MAX_Z` for an inclusive rectangle of up to 256 chunks. Coordinates are chunk coordinates. A range is checked against the same source-slot and lineage requirements as a target file.
- The overworld must use the standard-height flat generator and support 1.21.11 format. The tool supports built-in vanilla datapacks, with explicit `--paper-compat` for the known Paper chat-only pack and metadata-only Bukkit pack from the R2 PoC. This mode requires the operator to know the source used that Paper built-in pack. Custom packs, flat decoration/lakes, external target records, occupied selected companion slots, new structure starts, or structure references without matching saved roots cause a failure. The import scope covers only the overworld.
- Nonempty donor entity records are rejected by default. `--allow-r2-structure-villager` admits the single audited plains village spawn in `(5,3)` from the exact trusted R2 snapshot. Select `(5,2)` together with `(5,3)` so vanilla can complete the villager's chunk through the adjacent force-load ticket while the villager stays at its structure spawn. Both chunks must reach `full`. The tool requires the structure spawn and POI companion, verifies the unchanged village root and exact pristine villager NBT, and scans both world copies for UUIDs in entity regions, proto terrain records, and passengers. An occupied source slot, missing spawn, previously saved UUID, or unreadable inventory fails the import.
- The new output directory must be absent, separate from the source and official run, and have an existing parent. The tool stages beside the destination and publishes via an atomic no-replace rename on Windows, Linux with `renameat2`, or macOS with `renamex_np`. Readers opening the final path see the completed directory. Use sufficient free space for a source copy, a temporary official run, and the output copy.

## Commands

Pass the same source, source manifest, optional pristine manifest, pack compatibility, target selection, and structure-villager opt-in to each command. An opted-in run records the directly acknowledged targets and the adjacent-ticket target separately.

| Command | Additional arguments | Result |
| --- | --- | --- |
| `prepare` | `--jar JAR --accept-eula --output NEW_WORLD` | Runs vanilla and publishes the selectively prepared world. |
| `generate` | `--jar JAR --accept-eula --output NEW_RUN` | Publishes the official run with its console, commands, donor world, and hash manifest. The JSON result includes `run_manifest_sha256`. |
| `import` | `--official-run RUN --run-manifest-sha256 HASH --output NEW_WORLD` | Imports a separately reviewed output of `generate`. Keep the digest from the trusted generation run or receive it through a trusted channel. |
| `verify` | `--official-run RUN --run-manifest-sha256 HASH --output PREPARED_WORLD` | Reads the source, run and output and checks file scope, original region sectors and untouched slot headers, plus exact donor record bytes and timestamps at selected slots. Run before opening the output in a server. |
| `benchmark` | `--jar JAR --accept-eula` | Measures the official phases and the verified selective import on disposable copies. It also reports changed, added and removed slots in the raw official terrain output. |

The generation commands accept `--java JAVA_EXE` and `--settle-seconds SECONDS`. Java defaults to `JAVA_HOME` or `PATH`. The default five seconds is spent ticking normally after the official server acknowledges every `forceload add` command. The run binds to loopback with an enforced empty whitelist. The CLI confirms the seed on the official console, validates typed `WorldGenSettings`, verifies the post-run datapack selection and enabled features, then checks the saved chunks after `save-all flush` and successful shutdown. For a longer run or a different world, allow more settle time if a selected chunk has yet to reach `full`.

From the repository root, with `build/tmp` already present, the R2 fixture can be prepared using these pinned test inputs:

```bash
python tools/flat-world-prepare/flat_world_prepare.py prepare \
  --source fixtures/world-20261209 \
  --source-manifest tools/flat-world-prepare/tests/r2-source-hashes.json \
  --pristine-manifest tools/flat-world-prepare/tests/r2-source-hashes.json \
  --targets tools/flat-world-prepare/tests/r2-targets.json \
  --paper-compat --jar _testserver/cache/mojang_1.21.11.jar --accept-eula \
  --output build/tmp/r2-prepared
```

The published world retains the source `level.dat`, unrelated files, all unselected region records and their timestamps, and completed selected slots. Vanilla writes many neighboring chunks during generation. Their changes stay in the official run. For each imported target, the output carries the original official compressed terrain record, including saved lighting, ticks, structures and block entities. Supported companion records from the same run are included only at selected slots whose source companions are absent. The importer checks saved structural linkage. It does not claim that a selective import regenerates or completes an entire partially saved world.

## Test

```bash
python -B tools/flat-world-prepare/tests/test_offline_cli.py
```

The integration suite checks the 24-target default-policy import, the 26-target structure-villager opt-in, and a missing-chunk range on a disposable copy. To prepare the 26-target world, use `tests/r2-light-source-targets.json` in place of the 24-target list and add `--allow-r2-structure-villager --settle-seconds 12` to the example above. `FLAT_WORLD_TEST_JAR` can point to the pinned jar. To reuse trusted generation artifacts, set `FLAT_WORLD_TEST_RUN` and `FLAT_WORLD_TEST_RUN_SHA256` for the 24-target run, or `FLAT_WORLD_TEST_VILLAGER_RUN` and `FLAT_WORLD_TEST_VILLAGER_RUN_SHA256` for the 26-target run.
