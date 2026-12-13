# Paired Minecraft 1.21.11 server baseline

This harness measures AstriumCore Release and the unmodified Mojang server on Windows, with a Linux sampler for a compatible native build. It runs both against disposable copies of the same pregenerated world. The two workloads are idle with zero players and controlled Minecraft server-list status plus ping. The status client never enters LOGIN.

## Plan and run

Use Python 3.11 or newer, the pinned JDK `21.0.3+9`, and the genuine 1.21.11 Mojang server bundler. By default the harness uses the local MSVC Release host and bridge, compiled Java runtime and demo classes, and the runtime dependency list. Override the corresponding paths for another build. The benchmark copies and fingerprints the runtime files into each AstriumCore run directory. It uses an explicit classpath, so its application CDS archive is disabled for this isolated profile.

Prepare a vanilla-only flat save separately. It must be initialized on 1.21.11, contain saved overworld region files, and match the selected seed in `level.dat`. Preserve all dimensions and companion files. Keep the source offline and remove a stale `session.lock` from the disposable master snapshot after its preparation server has cleanly exited. Staging checks all source files and compares each clone to the original hash manifest. Prepare the relevant chunks and neighboring halo before measuring. The harness validates the save identity and region presence. It neither generates nor verifies the status of individual chunks. For the controlled profile, use peaceful difficulty with spawning, random ticks, daylight and weather advancement disabled in the master save. The harness records the saved rules and does not edit the master.

After concurrent builds, tests and servers have stopped, inspect the plan. It validates the real inputs, prints the complete JSON plan, and creates no output directory or listeners.

```powershell
$py = 'G:/python3.12/python.exe'
$common = @(
  '--jdk', 'F:/JDK21/jdk-21.0.3+9',
  '--world', 'build/tmp/server-bench-master-3/world',
  '--repetitions', '1', '--warmup-seconds', '5', '--measure-seconds', '10',
  '--status-rate', '5'
)
& $py -B tools/server-bench/bench.py plan @common --out build/tmp/paired-benchmark-smoke
```

Run the same plan with an accepted [Minecraft EULA](https://aka.ms/MinecraftEULA).

```powershell
& $py -B tools/server-bench/bench.py run @common --out build/tmp/paired-benchmark-smoke --accept-eula
```

For the nominal baseline, use `--repetitions 6 --warmup-seconds 60 --measure-seconds 120 --status-rate 10 --status-parallelism 4` and a new output directory. Both workloads run by default. Each pair executes sequentially, reversing order every repetition. `--port` sets the first loopback port. Each process gets a different consecutive port so repeated connections and TIME_WAIT cannot contaminate the next bind. The defaults are seed `1234567890`, view/simulation `4/4`, 10 slots, no login, and compression threshold 256. Mojang empty-server pausing is disabled. Use `--workload idle` or `--workload status` for a single workload. The default Mojang flags are `-XX:+UseG1GC -Xms512M -Xmx2G -jar <pinned original> nogui`. The current embedded JVM hardcodes `-Xmx256m`. These are explicit product profiles. A heap-controlled rerun can set both `--mojang-xms` and `--mojang-xmx` to a cap the unmodified server demonstrably sustains.

The Linux sampler uses `/proc` and does not require third-party packages. Supply the native `--astrium-host`, `--bridge`, local `--deps`, and the same version of `--jdk`. Linux process-private commit is reported as unavailable. Native server compatibility on Linux requires independent validation.

## Evidence and trace

- `manifest.json` contains the input digests, full commands, settings, environment identity, planned ports and world hashes. If the repository metadata is unavailable, source fingerprints and binary hashes remain, while `source_git_head` is `null`. The fingerprint identifies the measured binary rather than proving how it was built.
- `events.jsonl` records monotonic phase boundaries. AstriumCore readiness uses its hold marker after login is enabled. Mojang readiness uses the `Done` marker. Both verify a status/pong immediately afterward, outside the workload window. Startup includes a fresh Mojang bundler extraction and is an observed time to each readiness marker and to the matching status exchange. OS cache state remains uncontrolled despite the fresh process and clone.
- `samples.jsonl` has per-PID user and kernel CPU and memory samples, with startup sampled near 100 ms and steady state near 1 s. The result reports per-phase sampled metrics, server CPU core equivalents, and host CPU busy percentage. The whole-process peak counters can include earlier phases. Windows private bytes and private commit are overlapping counts, while extended PSAPI can report private working set and shared commit. Linux reports file-backed, shared-memory and anonymous RSS from `/proc`, plus private/shared RSS and PSS at phase boundaries where `smaps_rollup` permits. Windows OS mapping categories and exact AstriumCore bridge-region residency require separate mapping diagnostics. Host-wide commit can include unrelated jobs, proxies and clients.
- `status.jsonl` records dispatch time, success, status and ping timings, and framed Minecraft application bytes in each direction. The driver uses a fixed offered rate with bounded concurrency. A dispatch miss or transaction failure invalidates the pair and remains in its evidence. TCP/IP header and retransmission bytes require network tracing. Smaller status frames may reflect differences in JSON fields.
- `server.log`, `result.json` and `summary.json` retain each exit code, timing, and rejected pair. Mojang receives its normal `stop` command. AstriumCore uses its timed normal shutdown and must report `G1-OK`. The harness force-kills only after an error or a shutdown timeout. Standalone status has no PLAY load. Startup, no-player operation and status responses cannot establish equivalent chunk, entity, dimension, save or gameplay work.

For a diagnostic external capture, use `--trace-command` with a JSON argument array and a literal `{pid}` placeholder. The harness starts this process after readiness and records its exit status and stdout/stderr as `trace.log`. `{run_dir}` and `{endpoint}` are also available. Use a tracer or wrapper that records only the supplied PID and exits cleanly after the server exits. No command shell is used. For Linux, an optional example with a locally installed and permitted `perf` is `--trace-command '["perf","stat","-o","{run_dir}/perf-stat.txt","-p","{pid}"]'`. On Windows use an approved ETW or performance counter wrapper with the same PID contract. Keep diagnostic runs separate from headline measurements until trace overhead has been measured. A CSV-capable AstriumCore binary also accepts `--astrium-ticks`. It writes `astrium-ticks.csv` in the run directory for an Astrium-only diagnostic. The paired baseline leaves tick instrumentation off.

## Offline checks

```powershell
& G:/python3.12/python.exe -B tools/server-bench/test_offline.py -v
```

The suite stages synthetic inputs in a temporary directory, checks world and artifact validation, verifies packet bytes without a socket, and samples only the test Python process.
