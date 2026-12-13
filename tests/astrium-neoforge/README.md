# NeoForge 1.21.11 headless coexistence audit

This audit exercises the official NeoForge **21.11.48** production client (FancyModLoader **10.0.36**) with the staged Minecraft **1.21.11** release and the supplied JDK **21.0.3** on Windows x64. It does not start a window, a render thread setup, a server, or a game loop. It makes no changes to existing installations, global profiles, production Java sources, or earlier test evidence.

## Reproduce

From the workspace root, with Python 3.12, the staged Mojang client/metadata under `build/tmp/mcclient`, the supplied JDK, and the two round-23 candidate jars in their existing locations:

```bash
python -B tests/astrium-neoforge/run.py stage
python -B tests/astrium-neoforge/run.py baseline
python -B tests/astrium-neoforge/run.py original
python -B tests/astrium-neoforge/run.py named
python -B tests/astrium-neoforge/run.py driven
```

Use `--java PATH` before the action for a different JDK 21 installation. The runner verifies the original and named candidates against the exact SHA-256 pins below; it does not rebuild either. Each launch makes a fresh instance in `build/tmp/astriumclient/coexistence-round23/neoforge/`, with the exact Java argv and combined stdout/stderr retained in that instance. Exit **73** is the required Java checkpoint; a passing Python audit exits **0**. `original` succeeds as a regression reproduction only if it sees the expected namespace mismatch (zero hooks).

### Pinned inputs and recipe

- Official [NeoForged Maven metadata](https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml) showed `21.11.48` as the highest numeric, non-beta `21.11.x` release in the checked snapshot. The runner itself does not follow latest.
- Official [21.11.48 installer](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.11.48/neoforge-21.11.48-installer.jar) matches its [published SHA-256](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.11.48/neoforge-21.11.48-installer.jar.sha256): `1f14a4bac4aa885a497550fa5a8374451b7014cec27e1bb69ab16742fb689db0`.
- Embedded installer and launcher metadata SHA-256: `ceb653d3b1a1e899a7761a7943796416eeaaf66e42fa7b9223019a6649e127e5` and `33c353712a8e69c26c5269a97f5cd6c5c03a1d649ea77e3c16e3fbf3b3b61bc3`, respectively. The embedded profile uses `net.neoforged.fml.startup.Client`; no Forge launch path or third-party launcher is used.
- Mojang metadata SHA-1: `48375a2045a20182f402770c146485c94aef4d12`. Mojang client SHA-1: `ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd`. Their SHA-256 pins are in [the runner](./run.py). All 107 staged inputs were checked against metadata size and SHA-1, with the resulting [SHA-256 inventory](../../build/tmp/astriumclient/coexistence-round23/neoforge/input-artifacts.sha256) recorded. The Windows libraries, Mojang client and asset index are copied into the audit's own install; missing pinned inputs are downloaded only over HTTPS from allowed official repositories with size caps.
- The installer GUI is never run. The pinned Mojang mapping is checked directly against Mojang metadata; then official InstallerTools `4.0.6` runs the pinned installer's `PROCESS_MINECRAFT_JAR` client recipe using NeoForm `20251209.172050` mappings and the embedded binary patch. The [official processor log](../../build/tmp/astriumclient/coexistence-round23/neoforge/process-client-edn0qvpb/official-process-client.log) exited 0, and the [generated client SHA-256 record](../../build/tmp/astriumclient/coexistence-round23/neoforge/processed-client.sha256) is `e5aa7da9e4caca2576d668403dde51af1334127d4419ee73b837964de34770d4` for this stage.
- Original `[candidate]` SHA-256: `bb698568241745bad2c6b6c693329fd20b4f44f5ff1b07e273097dc857f7fa8b`. Updated `[candidate-named-01]` SHA-256: `5001f9d933b79950e90d6f58135ae5f5d63a3fdee06c5a5459fce095ac1a3e65`.

### Evidence from the final gated rerun

| Run | Observed result |
| --- | --- |
| [No-Astrium baseline](../../build/tmp/astriumclient/coexistence-round23/neoforge/baseline-6zifd3j9/production-client.log) | Official FML reports `CLIENT in PROD`, discovers the fixture from the isolated mods directory, constructs the `@Mod`, emits `FMLConstructModEvent`, and defines six Mojang-named classes from the patched jar. The real `Main` reaches the pre-render checkpoint. |
| [Original candidate](../../build/tmp/astriumclient/coexistence-round23/neoforge/original-u5jfwq0v/production-client.log) | Same production bootstrap and independent Astrium addon initialization. Both loaders see the same Astrium API/hook classes, but the JVM bytecode observer sees **zero** of the 11 advertised hook sites in NeoForge's Mojang-named game types. This is the observed coexistence mismatch, not a crash or missing API identity. |
| [Named candidate](../../build/tmp/astriumclient/coexistence-round23/neoforge/named-4n52gpeo/production-client.log) | Same production checkpoint; **11 distinct** injected sites across six real classes independently observed in the bytes passed to the JVM after Astrium. `ClientMod`, `Events`, and `AstriumHook` each resolve to the same system-loader `Class` object through NeoForge's `TransformingClassLoader`, and the `minecraft` module can read that class's module. No game-loop callbacks ran before the guard. |
| [Named candidate, separately driven](../../build/tmp/astriumclient/coexistence-round23/neoforge/driven-pujw4341/production-client.log) | Synthetic calls from the real `minecraft` module before the same cutoff delivered `onClientStart`, `onClientTick`, and action 1/key 75 with the real Mojang-named `KeyEvent`; the real clientbound codec encoded, decoded and dispatched the 12-byte `ASTRIUM-SELF` payload to the expected addon callback (`ready=true`, `received=1`, `dispatches=1`, `isolated=0`). Each callback checked its addon context loader. No linkage/private-access error on these tested paths, no extra game-module opens, no live network session. |

### Guard and limits

FML's splash is explicitly disabled in each isolated game configuration. The test-only [guard agent](./HeadlessGuard.java) requires the single exact `RenderSystem.initRenderThread()` invocation in patched `Main.main`, stops immediately before it after `ClientModLoader.begin()`, and fails closed on unexpected GLFW, TinyFD, AWT Window, or render initialization. Launch-time LWJGL graphics library overrides add a separate safeguard. The production runs do not call Astrium hooks directly; the fixture defines the six target classes without initializing them. Only `driven` inserts synthetic calls at the checkpoint, so even its success is not evidence of game-driven callbacks, actual HUD/window behavior, an actual connected game session, or later NeoForge client setup/reload events.
