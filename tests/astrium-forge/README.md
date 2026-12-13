# Minecraft Forge 1.21.11 headless coexistence probe

This probe uses the [official Forge 1.21.11 download index](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.21.11.html), recommended Forge **61.2.4**, and cached official Mojang 1.21.11 client files. It tests Forge, not NeoForge. The observed runs used Microsoft OpenJDK 21.0.3+9-LTS on Windows x64.

## Reproduce

From the workspace root with Python 3.12, JDK 21 (`JAVA_HOME` or `--java`), and the pre-existing Mojang cache:

```powershell
python tests/astrium-forge/run.py install
# Set $stage to the new install-* directory printed by the preceding command.
python tests/astrium-forge/run.py boot --stage $stage
python tests/astrium-forge/run.py boot --stage $stage --agent build/tmp/astriumclient/coexistence-round23/candidate/agent.jar --expect-hooks 0
python tests/astrium-forge/run.py boot --stage $stage --agent build/tmp/astriumclient/coexistence-round23/candidate-named-01/agent.jar --expect-hooks 11
python tests/astrium-forge/run.py boot --stage $stage --agent build/tmp/astriumclient/coexistence-round23/candidate-named-01/agent.jar --expect-hooks 11 --drive
```

`install` creates its own disposable stage; `prepare` followed by `install --stage $stage` can be used to split download/staging from installer execution. Only Forge profile libraries missing from the Mojang cache are fetched over official HTTPS; the installer itself runs with `--installClient <stage> --offline`. The pinned `srgutils` from the installer profile sanitizes the verified cached Mojang mapping into the exact output required by Forge's `DOWNLOAD_MOJMAPS` processor, so the processor does not fetch Mojang data. The real official installer runs its client remapper and binary patcher. The runner checks that the installed profile exactly matches the installer profile and verifies each launch artifact. An install or boot uses a fresh work directory and isolated environment; no global launcher profile or version is modified. The cache is read only. This runner is Windows x64 only.

Boot invokes the installed profile's `net.minecraftforge.bootstrap.ForgeBootstrap` with `--launchTarget forge_client`, ModLauncher 10.2.6, and `-Xverify:all`. `earlyWindowControl=false` disables Forge's own early splash. The test agent also guards window/GLFW initialization: unexpected graphics entry exits 44 and is a failure. `42` plus `FORGE_PROBE PRE_WINDOW_STOP` is the deliberate Java success exit; the Python runner translates it to exit `0` only when it also sees the Forge fixture constructed. The breakpoint is immediately after the `Minecraft` superclass constructor and before the Minecraft window/renderer. The official `Main` has already assigned the render thread at this point, which is not renderer or window creation.

The constructor hook asks the real Forge `ModLoader.gatherAndInitializeMods` to construct the discovered `@Mod` fixture early. This is a test-only checkpoint: the unmodified client ordinarily calls that stage via `ClientModLoader.begin` **after** creating its window and initializing its renderer. The Astrium addon's JAR is separate from Forge's `mods` directory. For `--drive`, the probe retains the candidate's genuine injected entry instructions in `Minecraft.run`, `Minecraft.tick`, and `KeyboardHandler.keyPress`, checks their opcodes/operands, and replaces only the following method bodies with `RETURN`. It then invokes those methods in the real game class instances with a real game-loader `KeyEvent`. The packet check uses the public Astrium self-test and actual game clientbound codec entirely in process; it does not establish a server connection or exercise the packet-listener hook. HUD, rendering, input from a real window, live networking, later Forge lifecycle, and normal gameplay were not exercised.

## Recorded run: `install-zr9w6axa`

| Run | Result | Evidence |
| --- | --- | --- |
| Official offline installer | Exit `0`; official processor output verified | [installer.log](<../../build/tmp/astriumclient/coexistence-round23/forge/install-zr9w6axa/installer.log>) |
| Forge baseline | Java `42`, runner `0`; Forge fixture constructed, 0 Astrium hook sites | [baseline bootstrap](<../../build/tmp/astriumclient/coexistence-round23/forge/baseline-1xp64tfy/bootstrap.log>) |
| Original candidate | Java `42`, runner `0`; Astrium addon initialized, 0 hook sites and 0 startup callbacks | [original candidate bootstrap](<../../build/tmp/astriumclient/coexistence-round23/forge/candidate-9zgbj021/bootstrap.log#L31-L53>) |
| Fixed candidate, observe only | Java `42`, runner `0`; 11 unique injected sites across six target classes, Forge fixture constructed | [fixed candidate bootstrap](<../../build/tmp/astriumclient/coexistence-round23/forge/candidate-5dvmscy1/bootstrap.log#L31-L70>) |
| Fixed candidate, driven | Java `42`, runner `0`; 11 sites, start `1`, tick `1`, key `1`, payload `1`; local codec 12 bytes, sent `0`, decoded/dispatch `1` | [driven bootstrap](<../../build/tmp/astriumclient/coexistence-round23/forge/driven-wcix9haz/bootstrap.log#L69-L89>) |

The real patched client defines `net.minecraft.client.Minecraft` with `run`, `tick`, and `runTick(boolean)`. Both `gfj` and `net.minecraft.class_310` are absent under the actual Forge game loader. Forge's production handler reports the naming label `mcp`, but the relevant class and method symbols observed in the JVM are Mojang-named. The defining loader is `cpw.mods.modlauncher.TransformingClassLoader` named `TRANSFORMER`, module `minecraft@1.21.11`. Its Java `getParent()` is `null`; resolving `astrium.AstriumHook`, `astrium.Events`, and `astrium.ClientMod` through the game loader nevertheless returns the exact system/app-loader classes. The game module can read that unnamed module and opens `net.minecraft.client` to it (`trySetAccessible()` succeeded for private final `Minecraft.resourcePackDirectory`). The genuine Forge fixture module `astrium_forge_probe` was defined by that same game loader, while FML's `ModLoader` was in `net.minecraftforge.securemodules.SecureModuleClassLoader` (`LAYER PLUGIN`), module `net.minecraftforge.fmlcore`.

## Artifact and source pins

| Artifact | Algorithm | Digest |
| --- | --- | --- |
| [Official Forge installer](https://maven.minecraftforge.net/net/minecraftforge/forge/1.21.11-61.2.4/forge-1.21.11-61.2.4-installer.jar) | published SHA-1 | `d110e0020d37995f8d7bf92fb6b90b0aa34ec4c2` |
| Same installer | observed SHA-256 | `b1c3ee57baded63f7591293134ff079b69cacef3317d2e6783b28d92cfdc2bf4` |
| Forge universal | official profile SHA-1 / observed SHA-256 | `d346fc838d53276e5a830915fc2872fea9437bc4` / `27ac9a872a18ddcd99b34fd210501f589e3cd65f075fcb0f9d90aef6ff591b56` |
| Forge patched client | official profile SHA-1 / observed SHA-256 | `f2a31288eeb181a9004f90c8921fe76196e72bf1` / `bc6a1d55a1f7bb1a3649e74d35947ec920155d3670d41cbd957c631d14551a62` |
| Mojang 1.21.11 metadata, client and mappings | SHA-1 (respectively) | `48375a2045a20182f402770c146485c94aef4d12`, `ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd`, `031a68bebf55d824f66d6573d8c752f0e1bf232a` |
| Original Astrium candidate | SHA-256 | `bb698568241745bad2c6b6c693329fd20b4f44f5ff1b07e273097dc857f7fa8b` |
| Fixed Astrium candidate | SHA-256 | `5001f9d933b79950e90d6f58135ae5f5d63a3fdee06c5a5459fce095ac1a3e65` |

Probe source SHA-256 at the driven run:

| Source | SHA-256 |
| --- | --- |
| [run.py](<run.py>) | `e5ef0cd0cebbbbdaa22eb6c85d81f1c522c4cc9b02073609c779d5a9fa7654e1` |
| [HeadlessProbe.java](<HeadlessProbe.java>) | `f130c48c4a3c744beb453266ef32720f93d42f464c2b5644e1b95563943f3c37` |
| [ForgeFixture.java](<ForgeFixture.java>) | `040170d056e4f7e70db57a82083ac4262df93200fea325b3f662725c35fc7635` |
| [AstriumFixture.java](<AstriumFixture.java>) | `415cbce941838d38293b5e6d62fd28d1820e725f32f98aec8ebd444c001db937` |
| [PrepareCachedMappings.java](<PrepareCachedMappings.java>) | `8cbc0cf76caa35a45c47e5d2287ba9baedee4286d9e48f5ea023b4d5182f9e76` |
