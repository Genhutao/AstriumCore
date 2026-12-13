# AstriumClient plugin-message echo fixture

The fixture uses the official Minecraft 1.21.11 client JAR, an external AstriumClient mod, and a Bukkit plugin. It sends a NUL-terminated `minecraft:register` for `astrium:echo_fixture` and immediately sends the 21 bytes `004153545249554dff0001027f80feff000a0d00ff` on that channel. The server addon registers both directions through `Bukkit.getMessenger()`. It echoes the bytes through `Player.sendPluginMessage` after checking the sender's registered channels and Bukkit primary thread. The client compares all bytes on its public Networking receiver and records a pass on the following client tick.

From the repository root on the Windows fixture host, build the two addon JARs and the current AstriumClient agent, then verify the official JAR bindings without starting Minecraft or a server.

```sh
python -B tests/astrium-echo/build.py
```

The offline JVM probe exercises the real Mojang clientbound and serverbound packet codecs under `-Xverify:all` and compares their serialized identifiers and bytes. It checks the production agent's actual transformed class signatures and exercises local receiver dispatch. The result is in [offline-bindings.log](../../build/tmp/astriumclient/echo/offline-bindings.log). [build-proof.json](../../build/tmp/astriumclient/echo/build-proof.json) records the source, JAR and official client hashes.

Run the following command when the real-client desktop fixture is available. Give `--run` a fresh name directly inside the isolated output directory. Supply `--host` if the AstriumCore binary under test is elsewhere. Its bridge DLL must be beside it. The endpoints run sequentially and each uses a disposable loopback server process and client game directory. `ours` is AstriumCore and `bukkit` is the distinct 1.21.11 CraftBukkit build already used by the traffic runner.

```sh
python -B tests/astrium-echo/run.py --run live-2 --targets ours paper bukkit
```

The runner verifies the fixture server's loopback binding and offline login settings, waits for the addon and for one official-client Play session with bidirectional keep-alives, then releases the client tick trigger. Its report joins the Java addon and client callback markers with the three ordered Play frames. It validates the complete capture, reads those original frame spans by offset and SHA‑256, independently decodes the packet IDs and identifiers, and compares the binary bodies to the expected values. The report includes raw frame and deframed body offsets, both traffic directions, and the client send, callback and pass ticks. Each endpoint writes an `echo-verification.json` on success and the overall run writes `results.json`.

## Verified live result

The official Minecraft 1.21.11 client completed the echo on AstriumCore, Paper, and CraftBukkit. All three produced identical original frames for the registration, request, and echo, in that order. Each server reached the Bukkit addon on the primary thread with the channel registered. Each client received the echo on `Render thread` and passed on the following tick. [Run results](../../build/tmp/astriumclient/echo/live-1/results.json)

| Server | Validated frames | Client send → receive → pass ticks | Evidence |
| --- | ---: | --- | --- |
| AstriumCore | 277 | 168 → 169 → 170 | [Echo verification](../../build/tmp/astriumclient/echo/live-1/ours/echo-verification.json) |
| Paper | 160 | 104 → 104 → 105 | [Echo verification](../../build/tmp/astriumclient/echo/live-1/paper/echo-verification.json) |
| CraftBukkit | 1,429 | 600 → 601 → 602 | [Echo verification](../../build/tmp/astriumclient/echo/live-1/bukkit/echo-verification.json) |

An offline review rechecked every original frame’s offset and hash, matched every deframed packet to its indexed bytes, and reconciled the totals with the finalized Play connection metadata. All 1,866 frames decoded successfully. The staged addon, agent, and mod matched their recorded build hashes, and the three server binaries had distinct hashes. [Independent capture audit](../../build/tmp/astriumclient/echo/live-1/independent-audit.json)

Verify a completed endpoint without launching processes.

```sh
python -B tests/astrium-echo/run.py --verify build/tmp/astriumclient/echo/live-1/ours
```
