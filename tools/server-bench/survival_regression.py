#!/usr/bin/env python3
"""Check startup modes and run both real survival suites serially under one new directory."""
from __future__ import annotations

import argparse
import datetime
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]


def check_startup(out: Path, host: Path, classes: Path, demo: Path) -> dict:
    """Check the normal demo baseline and both production switches without a client."""
    results = {}
    for mode in ('diagnostic', 'no-probe', 'env-no-probe'):
        directory = out / mode
        (directory / 'tools/codegen').mkdir(parents=True)
        shutil.copyfile(ROOT / 'tools/codegen/deps-cp.txt', directory / 'tools/codegen/deps-cp.txt')
        log = directory / 'host.log'
        env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
        command = [str(host), '40', '--fast', '--classes', os.pathsep.join(map(str, (classes, demo)))]
        if mode == 'no-probe':
            command.append('--no-probe')
        elif mode == 'env-no-probe':
            env['MCCHAJIAN_NO_PROBE'] = '1'
        with log.open('wb') as stream:
            try:
                result = subprocess.run(command, cwd=directory, env=env, stdout=stream,
                                        stderr=subprocess.STDOUT, timeout=120)
                code = result.returncode
            except subprocess.TimeoutExpired:
                code = 'timeout'
        data = log.read_text(encoding='utf-8', errors='replace')
        joins = data.count('[demo] join player=McPlayer event=PlayerJoinEvent')
        hits = data.count('[demo] damage entity=E')
        deaths = data.count('[demo] death entity=E2')
        entities = data.count('[entity] spawned=2')
        expected = (1, 2, 1, 1) if mode == 'diagnostic' else (0, 0, 0, 0)
        summary = re.search(r'^\[bukkit.json\] (.+)$', data, re.MULTILINE)
        counters = json.loads(summary[1]) if summary else {}
        ok = (code == 0 and (joins, hits, deaths, entities) == expected and counters.get('exceptions') == 0
              and (counters.get('dispatched', 0) > 0 if mode == 'diagnostic' else counters.get('dispatched') == 0))
        results[mode] = dict(ok=ok, exit=code, command=command, log=str(log.relative_to(out)),
                             joins=joins, hits=hits, deaths=deaths, entities=entities, bukkit=counters)
        print(f"{'PASS' if ok else 'FAIL'} startup {mode} joins={joins}, hits={hits}, deaths={deaths}", flush=True)
    return {'ok': all(row['ok'] for row in results.values()), 'runs': results}


def run(out: Path, name: str, script: str, options: list[str]) -> tuple[dict, list[str]]:
    command = [sys.executable, '-B', '-X', 'utf8', '-u', str(HERE / script), *options]
    log = out / (name + '.log')
    env = os.environ.copy()
    env.pop('PYTHONOPTIMIZE', None)  # The protocol fixtures use Python assertions.
    started = time.monotonic()
    with log.open('wb') as stream:
        result = subprocess.run(command, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT)
    lines = log.read_text(encoding='utf-8', errors='replace').splitlines()
    elapsed = round(time.monotonic() - started, 2)
    print(f'{name} exit={result.returncode} ({elapsed}s)  {log}', flush=True)
    if result.returncode:
        print(*lines[-12:], sep='\n', flush=True)
    return {'exit': result.returncode, 'seconds': elapsed, 'command': command, 'log': log.name}, lines


def death_results(out: Path, result: dict, lines: list[str]) -> None:
    groups = {'self_tests': 0}
    active = 'self_tests'
    for line in lines:
        if line.startswith('Scenario '):
            active = line.removeprefix('Scenario ')
            groups[active] = 0
        elif line.startswith('PASS '):
            groups[active] += 1
    sessions = sorted(out.glob('player-death-*/*/*.log'))
    closed, inconsistent = [], []
    for path in sessions:
        text = path.read_bytes()
        if b'[host] plugin-requested shutdown complete' in text:
            closed.append(path)
        if b'[mobs] rebuilding inconsistent entity index' in text:
            inconsistent.append(str(path.relative_to(out)))
    result.update(scenarios=len(groups) - 1, passes=sum(groups.values()), by_scenario=groups,
                  sessions=len(sessions), clean_stops=len(closed), index_rebuilds=inconsistent)
    result['ok'] = (result['exit'] == 0 and result['scenarios'] > 0 and all(groups.values()) and
                    len(sessions) >= result['scenarios'] and len(closed) == len(sessions) and not inconsistent)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, default=ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe')
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    parser.add_argument('--world-dir', type=Path, default=ROOT / 'fixtures/world-20261209')
    parser.add_argument('--out', type=Path, help='New output directory, defaults to a fresh temp directory')
    args = parser.parse_args()
    if not args.host.is_file() or not (args.world_dir / 'level.dat').is_file():
        parser.error('host or fixture level.dat missing')
    for path in (args.classes, args.demo, args.world_dir / 'region', args.world_dir / 'data'):
        if not path.is_dir():
            parser.error(f'directory missing: {path}')
    if args.out:
        out = args.out.resolve()
        if out.exists():
            parser.error(f'refusing to reuse an existing output directory: {out}')
        out.mkdir(parents=True)
    else:
        out = Path(tempfile.mkdtemp(prefix='astrium-survival-'))
    print(f'Regression files in {out}', flush=True)
    common = ['--host', str(args.host.resolve()), '--classes', str(args.classes.resolve()),
              '--demo', str(args.demo.resolve())]
    world = args.world_dir.resolve()
    summary = {'started': datetime.datetime.now(datetime.timezone.utc).isoformat(), 'out': str(out)}
    summary['startup'] = check_startup(out, args.host.resolve(), args.classes.resolve(), args.demo.resolve())
    death, lines = run(out, 'player-death', 'player_death_probe.py', [
        *common, '--world-dir', str(world), '--out', str(out), '--all'])
    death_results(out, death, lines)
    summary['player_death'] = death
    path = out / 'summary.json'
    path.write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
    environment, lines = run(out, 'environment', 'survival_probe.py', [
        *common, '--region', str(world / 'region'), '--out', str(out / 'environment')])
    counts = re.search(r'RESULT (?:PASS|FAIL) \((\d+)/(\d+) checks passed\)', '\n'.join(lines))
    passed, total = map(int, counts.groups()) if counts else (0, 0)
    environment.update(passes=passed, checks=total, ok=environment['exit'] == 0 and passed == total > 0)
    summary.update(environment=environment, ok=summary['startup']['ok'] and death['ok'] and environment['ok'],
                   finished=datetime.datetime.now(datetime.timezone.utc).isoformat())
    path.write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
    print(f"Scenarios {death['scenarios']}, PASS groups {death['passes']}, "
          f"clean stops {death['clean_stops']}/{death['sessions']}, environment {passed}/{total}")
    print(f"{'PASS' if summary['ok'] else 'FAIL'}  {path}")
    return 0 if summary['ok'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
