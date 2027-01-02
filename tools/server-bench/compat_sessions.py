"""Run a real same-player session across selected releases, then reopen each isolated world."""
import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import shutil
import subprocess
import time

from merchant_compat_probe import (CLASSIC, EXTRA_RELEASES, LOOPBACK, PATCHES, VERSIONS,
                                   compile_plugin, environment, free_ports,
                                   official, offline_id, require, sha256_file,
                                   tree_snapshot, write_json)

VERSIONS_TO_CHECK = {
    release: p for p in sorted(VERSIONS)
    for release in PATCHES.get(p, (*EXTRA_RELEASES.get(p, ()), VERSIONS[p]))
}


def _run(args, scenario, group, targets, plugin, cold=False):
    root = args.out / group
    stage = root / ('cold' if cold else 'live')
    classic = group == 'classic'
    stage.mkdir(parents=True)
    port = free_ports()[0]
    options = ['server-ip=' + LOOPBACK, f'server-port={port}', 'online-mode=false',
               'gamemode=' + scenario.gamemode,
               'network-compression-threshold=256', 'view-distance=2', 'difficulty=peaceful',
               'spawn-protection=0', 'max-players=4', 'level-name=world', 'pause-when-empty-seconds=-1']
    (root / 'server.properties').write_text('\n'.join(options) + '\n', encoding='utf8')
    if not cold:
        write_json(root / 'ops.json', [dict(name=scenario.player, uuid=str(offline_id(scenario.player)),
                                             level=4, bypassesPlayerLimit=False)])
        (root / 'plugins').mkdir()
        shutil.copyfile(plugin, root / 'plugins' / plugin.name)
        if not classic:
            shutil.copytree(args.world / 'region', root / 'world/region')
            shutil.copyfile(args.world / 'level.dat', root / 'world/level.dat')
    cp = os.pathsep.join((str(args.classes), str(args.demo), args.deps_cp.read_text('utf-8-sig').strip()))
    cmd = [str(args.host), '40', '--fast', '--no-probe', '--classes', cp, '--bind-ip', LOOPBACK,
           '--net-port', str(port), '--max-players', '4', '--store-area', '2', '--hold-seconds', '480',
           '--plugins', str(root / 'plugins')]
    for p in sorted({VERSIONS_TO_CHECK[v] for v in targets} - {774}):
        cmd += [f'--compat-{p}', str(args.tables / f'native{p}-tables')]
    if classic:
        cmd += ['--open-world-754' if cold else '--new-world-754', str(root / 'world')]
    else:
        cmd += ['--store-attach', str(root / 'world/region')]
    env = environment(args.java)
    env.update(MCCHAJIAN_OPS_JSON=str(root / 'ops.json'))
    log = stage / 'host.log'
    with log.open('xb') as stream:
        host = subprocess.Popen(cmd, cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT)
    rows = []
    try:
        for _ in range(1600):
            require(host.poll() is None, f'host startup failed: {log}')
            if b'holding for' in log.read_bytes():
                break
            time.sleep(.05)
        else:
            raise TimeoutError(log)
        versions = targets[:1] if cold else targets
        for i, release in enumerate(versions):
            p = VERSIONS_TO_CHECK[release]
            with ExitStack() as stack:
                index = len(targets) if cold else i
                client = scenario.client(args, stage, stack, port, release, p, scenario.player)
                row = scenario.exercise(client, index)
                if i + 1 == len(versions):
                    client.command('stop')
                    require(host.wait(timeout=45) == 0, 'unclean stop')
            if i + 1 < len(versions):
                marker = f'unregister player "{scenario.player}"'.encode()
                for _ in range(300):
                    if log.read_bytes().count(marker) >= i + 1:
                        break
                    time.sleep(.05)
                else:
                    raise TimeoutError(f'player not released: {log}')
            row.update(phase=stage.name, trace_sha256=sha256_file(client.path), saved=scenario.saved(root, index))
            write_json(stage / (release + '.json'), row)
            rows.append(row)
            print('PASS', group, stage.name, release, args.mode, 'session', i + 1, flush=True)
        text = log.read_text('utf8', errors='replace')
        require(not any(error in text for error in ('encode failed', 'Exception in thread', 'AssertionError',
                                                     '写回失败')), f'host errors: {log}')
        return rows
    finally:
        if host.poll() is None:
            host.terminate()
            host.wait(timeout=20)


def run_scenario(scenario_type, description):
    parser = argparse.ArgumentParser(description=description)
    for name in ('host', 'classes', 'demo', 'deps-cp', 'java', 'java25', 'world', 'tables', 'references',
                 'readback', 'out'):
        parser.add_argument('--' + name, type=lambda x: Path(x).resolve(), required=name == 'out')
    parser.add_argument('--releases', nargs='+', choices=tuple(VERSIONS_TO_CHECK))
    parser.add_argument('--mode', choices=scenario_type.modes, default=scenario_type.modes[0])
    args = parser.parse_args()
    scenario = scenario_type(args.mode)
    if scenario.malformed and (args.readback or args.references):
        parser.error('rejection probes contain intentionally malformed frames and cannot use stock replay')
    releases = args.releases or list(VERSIONS_TO_CHECK)
    require(len(set(releases)) == len(releases), 'duplicate releases')
    if not args.readback:
        require(all((args.host, args.classes, args.demo, args.deps_cp, args.java, args.tables, args.world)),
                'missing host, Java, table or world path')
        for source in (args.world, args.tables, args.classes, args.demo, args.host.parent):
            require(not args.out.is_relative_to(source.resolve(strict=True)), 'output inside inputs')
    if args.references:
        for release in releases:
            require(args.java25 if VERSIONS_TO_CHECK[release] >= 775 else args.java, 'missing Java')
    elif args.readback:
        parser.error('--readback requires --references')
    args.out.mkdir(parents=True, exist_ok=False)
    groups = {group: [v for v in releases if (VERSIONS_TO_CHECK[v] in CLASSIC) == classic]
              for group, classic in (('classic', True), ('tall', False))}
    source = args.readback or args.out
    if not args.readback:
        before = tree_snapshot(args.world)
        plugin = compile_plugin(args, *scenario.plugin)
        report = dict(schema=scenario.schema, mode=args.mode, host=sha256_file(args.host),
                      bridge=sha256_file(args.host.with_name('mcchajian_bridge.dll')), plugin=sha256_file(plugin),
                      classes=tree_snapshot(args.classes), source=before, uuid=str(offline_id(scenario.player)), sessions={})
        for group, targets in groups.items():
            if targets:
                rows = _run(args, scenario, group, targets, plugin)
                rows.extend(_run(args, scenario, group, targets, plugin, cold=True))
                report['sessions'][group] = rows
        require(before == tree_snapshot(args.world) and report['classes'] == tree_snapshot(args.classes),
                'input world or runtime changed')
        write_json(args.out / 'live.json', report)
    else:
        report = json.loads((source / 'live.json').read_text('utf8'))
    require(report['schema'] == scenario.schema and report['uuid'] == str(offline_id(scenario.player)), 'bad evidence')
    require(report.get('mode', scenario_type.modes[0]) == args.mode, 'wrong probe mode')
    report['stock'] = {}
    for group, targets in groups.items():
        if not targets:
            continue
        rows = report['sessions'][group]
        require([row['release'] for row in rows] == targets + targets[:1], 'incomplete version chain')
        files = {}
        for index, row in enumerate(rows):
            release = row['release']
            p = VERSIONS_TO_CHECK[release]
            phase = 'live' if index < len(targets) else 'cold'
            trace = source / group / phase / (release + '.bin.gz')
            require(row['phase'] == phase and sha256_file(trace) == row['trace_sha256'] and row['protocol'] == p,
                    f'wrong recording for {release}')
            scenario.verify(row, index)
            files.setdefault(release, []).append(trace)
        require(scenario.saved(source / group, len(targets)) == rows[-1]['saved'], 'wrong cold inventory')
        if args.references:
            for release, traces in files.items():
                java = args.java25 if VERSIONS_TO_CHECK[release] >= 775 else args.java
                checked = official(java, args.references, release, traces, args.out,
                                   expected=(len(traces), 0, len(traces)), box_literals=scenario.box_literals)
                report['stock'][release] = checked
                print('PASS stock', release, checked['frames'], 'frames', flush=True)
    write_json(args.out / 'report.json', report)
