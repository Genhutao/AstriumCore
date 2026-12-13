# One official client against Mojang 1.21.11 and AstriumCore

This diagnostic measures one Windows Java Edition client in PLAY against the genuine Mojang server and the selected AstriumCore Release build. It uses the official client executable code and the existing R2/R4 tick-input fixture. The fixture drives the client's native actions, including its normal TCP protocol. Both servers and the capture proxy bind to loopback. The runner stages disposable endpoint copies and writes the benchmark only under `build/tmp/server-play-bench`.

## Run after the baseline finishes

From the workspace root in PowerShell, on a Windows session that can render the official client's window:

```powershell
$py = 'G:/python3.12/python.exe'
$play = 'build/tmp/server-play-bench/run_play.py'
& $py -B $play plan live-02
& $py -B $play run live-02 --accept-eula
```

Use a new output name for every run. `plan` checks the pinned JDK `F:/JDK21/jdk-21.0.3+9`, Mojang server SHA-256 `f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726`, official client SHA-1 `ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd`, dependencies, assets index, and the world hashes. It opens no listeners or game processes. `run` alone launches the two endpoints sequentially. `--order astrium-first` reverses the default order. `--port` selects the first of four consecutive loopback ports. The default 180 s AstriumCore hold lets it exit on its normal timer and flush the clone. Mojang receives `stop` through its local console. Avoid using the keyboard or mouse in the client during automation. Fresh same-machine paired repetitions with alternating order are required for timing ranges.

The runner takes the common vanilla flat snapshot from `build/tmp/server-bench-master-3/world`. It checks full chunks in `[-6,6] × [-6,6]` and stages identical player saves at `(8.5, -59, 8.5)`. Creative mode permits one exact numbered dig and one exact numbered placement with the seeded hotbar item. Both endpoints use view and simulation distance 4, compression threshold 256, the same seed and no server plugins. The official client requests render distance 4 and uses its supported local simulation-distance option of 5. The multiplayer server controls the effective simulation distance through its 4/4 Join Game profile. AstriumCore runs with `--no-probe`; readiness on both sides comes from logs, and direct Quick Play supplies the only client connection. AstriumCore `--store-area 2` keeps the newly requested edge chunks outside the eager store footprint and differs from the separate baseline's store profile.

After PLAY readiness, the runner waits for the initial stream to be quiet for 5 s. It measures a fixed 40 s window by default. During the window the official client aims just inside the top face of the grass at `(9,-60,8)` and breaks it, then aims just inside the dirt top face beneath it to place cobblestone, walks straight across the boundary at `z=16`, and remains connected during the response/settling tail. The initial join and its streaming are sampled in their own phases. The measurement includes graphics-client and proxy contention even though the CPU and memory counters identify only the server PID.

Add `--with-chest` for a separate profile. It adds the prior vanilla-generated R5 donor record at chunk `(0,0)` to each clone and checks its seeded chest at `(8,-58,10)`. The client opens the chest and shift-clicks the stack of 13 test diamonds before editing or walking. An open/menu-contents response and a matching numbered click/close chain are required. After clean shutdown the chest must be empty and the player save must contain the stack with its original nested `custom_data`. The world proof and donor come from separate saves, and the chest profile uses identical staged hashes on both sides.

## Acceptance and evidence

- `manifest.json` records input hashes, commands, settings and world identity. Each `staged-world.json` records the exact clone after fixture staging. `summary.json` checks that those hashes match and the master still has its original contents.
- `capture/conn01/` retains the decoded index, verified raw frames and parsed payloads. `result.json` requires a unique direct protocol-774 login, an absolute start teleport and matching confirmation, 4/4 Join Game, 4 in any subsequent distance update, Player Loaded, echoed keep-alive ID, and no client or proxy protocol failure.
- A movement pass requires actual straight, level transmitted positions crossing into chunk `(0,1)`, a subsequent server view-center response for `(0,1)`, and previously unseen terrain sent after that response in valid batches acknowledged by the official client. Every newly observed chunk must be full in the source snapshot. The verifier decodes every block and biome cell in the new payloads and checks the bedrock/dirt/grass/air layers, plains biome and surface-height sample. It checks the accepted final position against the post-shutdown player save.
- Block actions must address the exact coordinates and receive acknowledgements with their respective sequence IDs. Any captured corresponding updates must agree. The target must persist as cobblestone and its backing as dirt. The initial state was grass, so unchanged player prediction and an unchanged save cannot pass.
- `samples.jsonl` records per-server-PID user/kernel CPU and memory at 500 ms and phase boundaries. `events.jsonl` relates the samples to startup, join, warmup, measurement and shutdown. The result includes CPU core equivalents and memory distributions by phase, application frame counts/bytes by direction, and proxy-observed timing for keep-alives, movement response and block acknowledgements. Proxy timings include scheduling and decode, and are distinct from server tick durations or network RTT.
- `summary.json` reports the scope of functional agreement and each endpoint's initial and movement chunk footprints. A shared range is checked by semantic state digest when both send the same coordinates. At 4/4 the footprint can differ. Any reported timing difference applies to the observed endpoint workload and this instrumented environment. General game simulation, entity AI, dimensions, save cadence, bandwidth including TCP headers, and high-concurrency performance require separate workloads.

Failures preserve logs, capture indexes and sampling files. If the official client never becomes ready, check `server.log`, `client.log` and `proxy.log` first. If the interaction or final-state gate fails, use `events.jsonl`, `commands.json`, `result.json` and the numbered capture rows to find the first missing or contradictory response. A missing or failed endpoint invalidates the pair. The historical R2/R4/R5 captures are offline fixture evidence and are not the new Mojang result.

## Two official clients: oversized-region crossing

The separate [two-client runner](<../../build/tmp/server-play-bench/run_two_players.py>) uses two disposable 1.21.11 game directories, distinct offline player saves and one proxy per client. Keep the two windows free of keyboard shortcuts and mouse clicks. `--mouse-isolation` prevents the official client's physical mouse-motion path from changing player view; it does not disable buttons, scroll, focus changes or desktop input elsewhere. The existing scripted look/aim/key calls and route checks are unchanged. The [test-only agent](<ClientMouseIsolationAgent.java>) validates the class origin and full byte fingerprint before replacing one mouse-to-player call in memory. It does not modify the official archive or the shipped AstriumClient. Both test clients must report successful application before any route commands, and the runner checks their final logs again.

```powershell
$py = 'G:/python3.12/python.exe'
$dir = 'build/tmp/server-play-bench'
$iso = "$dir/mouse-verify-local-01"
& $py -B tools/server-bench/build_play_mouse_isolation.py --output $iso
$run = 'two-lane-local-01'
$opts = @('--region-boundary', '--oversized-regions', '--crossings', '6',
          '--measure-seconds', '40', '--hold-seconds', '160', '--tick-samples',
          '--heap-diagnostic', '32m', '--port', '45710', '--order', 'vanilla-first',
          '--mouse-isolation', "$iso/mouse-isolation.jar")
& $py -B "$dir/run_two_players.py" plan $run @opts
# The next command opens two official client windows per endpoint, sequentially.
& $py -B "$dir/run_two_players.py" run $run @opts --accept-eula
& $py -B tools/server-bench/audit_mouse_isolated_play.py "$dir/$run" `
  --output "$dir/$run/mouse-and-metrics-audit.json"
```

The [build command](<build_play_mouse_isolation.py>) expects the existing pinned official client installation and the historical Astrium input fixture. It verifies the agent without opening a window, using HotSpot's full bytecode verification, with and without the input fixture, and tests rejection of the wrong code source. `plan` requires the generated JAR and its adjacent verification report. Pin the intended native host/library via `--astrium-host` and `--bridge` for before/after studies; use new output names, six free loopback ports per pair and reverse the endpoint order in the repeat. The 32 MiB Astrium initial heap is diagnostic, not the product default; the Mojang control keeps its documented JVM settings.

The [offline audit](<audit_mouse_isolated_play.py>) checks aim, input, positions and track transitions in the full recorded streams, not just the measurement window. The runner separately gates both sides on matched initial chunk footprints, per-leg chunk delivery/acknowledgement and unload sets, semantic terrain digests and saved positions. One valid pair is useful for this fixture, but not an estimate of peak server scale or a comparison of equivalent tick timings.

## Scale after the one-player gate

For later 2-, 5- and 10-client runs, pin an independent Java Edition protocol 774 client library that supports this exact version, such as a verified release of MCProtocolLib. Use loopback-only ordinary sessions with distinct offline identities, player data, tick drivers and capture streams. Qualify one library-driven session against the official-client gate before multiplying it. Each client needs a full login/configuration/PLAY state machine, registry application, loaded event, teleport confirmation, echoed keep-alives and chunk-batch acknowledgements. Count completed work only after the same response and saved-state checks as the official-client run. Use one endpoint process at a time and run a separate coordinator outside the server process.

Start with two clients on parallel nonintersecting edit lanes and stagger their joins. Repeat with 5 and 10 only once each previous count finishes the gates within the fixed window. Pre-generate a vanilla snapshot covering all starting positions, both endpoints' observed chunk fringe and the simulation halo. Pin the same layout for both endpoints, document overlapping chunk subscriptions, and assign each client a unique test block and any chest it can access. Record offered and completed actions per client, per-PID server CPU and memory, and the actual unique/total chunk work. A cohort with failed logins, unacknowledged batches or unverified final changes is invalid. No multi-client workload is implemented in the one-player runner.

## Offline verification

```powershell
& $py -B build/tmp/server-play-bench/test_offline.py -v
```

The suite checks the two snapshot clones, capture boundaries, an actual historical R2 terrain payload and its batch ack, an actual historical R4 numbered ack with a changed test coordinate, and PID sampling against the test Python process. It also checks that the two-client plan pins the mouse agent and proof and that missing, duplicate or refused application markers cannot pass. It does not open a socket or launch a game process.
