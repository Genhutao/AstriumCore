"""Isolated Windows HotSpot memory attribution (not a performance trial)."""
import argparse
import re
import subprocess
import time
from contextlib import ExitStack
from pathlib import Path

import bench


def committed_bytes(text):
    rows = {}
    for line in text.splitlines():
        total = re.fullmatch(r'Total: reserved=\d+, committed=(\d+)\s*', line)
        row = re.match(r'\s*-\s+(.+?)\s+\(reserved=\d+, committed=(\d+)\)', line)
        if total:
            rows['Total'] = int(total.group(1))
        if row:
            rows[row.group(1)] = int(row.group(2))
    if not {'Total', 'Java Heap', 'GC', 'Thread'} <= rows.keys():
        raise ValueError('Incomplete HotSpot NMT exit summary in bytes')
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--world', type=Path, required=True)
    parser.add_argument('--jdk', type=Path, required=True)
    parser.add_argument('--port', type=int, default=26920)
    args = parser.parse_args()
    if not 1024 <= args.port <= 65534:
        parser.error('two loopback ports are required')
    args.out.mkdir(parents=True)
    results = []
    for i, xms in enumerate((None, '32m')):
        out = args.out / ('default' if xms is None else f'xms-{xms}')
        a = bench.parse_args(['plan', '--world', str(args.world), '--out', str(out), '--jdk', str(args.jdk),
                              '--workload', 'idle', '--repetitions', '1', '--warmup-seconds', '3',
                              '--measure-seconds', '10', '--store-area', '2', '--port', str(args.port + i)])
        plan = bench.prepare(a)
        run = next(row for row in plan['runs'] if row['endpoint'] == 'astrium')
        argv = run['argv']
        argv[argv.index('--hold-seconds') + 1] = '15'
        root = bench.stage(a, run, plan)
        bench.write_json(out / 'manifest.json', plan)
        env = bench.clean_env(a, root, 'astrium')
        env['JAVA_TOOL_OPTIONS'] = ('-XX:NativeMemoryTracking=summary -XX:+UnlockDiagnosticVMOptions '
                                   '-XX:+PrintNMTStatistics -Xlog:gc+init=info' + (f' -Xms{xms}' if xms else ''))
        log_path = root / 'server.log'
        with ExitStack() as stack:
            log_sink = stack.enter_context(log_path.open('wb'))
            log = bench.LogReader(stack.enter_context(log_path.open('rb')))
            events = stack.enter_context((root / 'events.jsonl').open('w', encoding='utf-8', buffering=1))
            samples = stack.enter_context((root / 'samples.jsonl').open('w', encoding='utf-8', buffering=1))
            start = time.perf_counter()
            proc = stack.enter_context(subprocess.Popen(argv, cwd=root, env=env, stdout=log_sink,
                                                        stderr=subprocess.STDOUT))
            stack.callback(bench.stop_process, proc)
            os_metrics = bench.metrics_for(proc.pid)
            stack.callback(os_metrics.close)
            sampler = bench.Sampler(os_metrics, samples, start)
            steady = bench.observe_readiness(proc, 'astrium', log, events, sampler, run['port'], start + 45)
            bench.query(run['port'], a.status_timeout, 0, a.max_players)
            bench.sample_idle(proc, sampler, 'measure', steady + 4)
            if proc.wait(timeout=25) != 0:
                raise RuntimeError(f'Astrium exited with {proc.returncode}')
            output = log_path.read_text(encoding='utf-8', errors='replace')
            _, marker, report = output.rpartition('Native Memory Tracking:')
            if not marker:
                raise RuntimeError('JVM did not print its NMT exit report')
            report = marker + report
            (root / 'nmt.txt').write_text(report, encoding='utf-8')
            flags = [line for line in output.splitlines() if '[gc,init]' in line]
            (root / 'flags.txt').write_text('\n'.join(flags) + '\n', encoding='utf-8')
            if bench.scan_tree(a.world, reject_lock=True) != plan['world_files']:
                raise RuntimeError('world master changed')
            metrics = bench.summarize_metrics(sampler.points)['measure']
            results.append({'xms': xms, 'diagnostic_options': env['JAVA_TOOL_OPTIONS'],
                            'nmt_committed_bytes': committed_bytes(report), 'steady_os_metrics': metrics,
                            'run_dir': str(root), 'world_unchanged': True})
    bench.write_json(args.out / 'summary.json', results)
    print(f'Memory attribution recorded: {args.out / "summary.json"}')


if __name__ == '__main__':
    main()
