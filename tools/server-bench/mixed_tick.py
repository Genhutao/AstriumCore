"""Isolated mixed-load benchmark. Build the plugin via scripts/build-mixed-tick.ps1 first."""
import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import time

import psutil
from mixed_observer import Observer

ROOT = Path(__file__).resolve().parents[2]


def run(args):
    host = args.host.resolve(strict=True)
    out = ROOT / 'build' / 'mixed-runs'
    out.mkdir(parents=True, exist_ok=True)
    wd = Path(tempfile.mkdtemp(dir=out, prefix='run-'))
    print(wd, flush=True)
    region = wd / 'world' / 'region'
    region.mkdir(parents=True)
    for source in args.region.glob('*.mca'):
        shutil.copy2(source, region / source.name)
    if not (region / 'r.0.0.mca').is_file():
        raise ValueError('A 4x4 chunk test fixture at origin is required')
    (wd / 'plugins').mkdir()
    plugin = 'mixed_tick.dll' if os.name == 'nt' else 'mixed_tick.so'
    bridge = 'mcchajian_bridge.dll' if os.name == 'nt' else 'libmcchajian_bridge.so'
    if (args.roof_churn or args.roof_stress) and (not args.sync or not args.single or args.lamp_half != 1):
        raise ValueError('Roof fixture needs --sync --single and --lamp-half 1')
    if args.roof_churn and args.roof_stress:
        raise ValueError('Choose one roof mode')
    plugin_dir = ('build/roof-plugin' if args.roof_churn else
                  ('build/roof-stress-plugin' if args.roof_stress else 'build/mixed-plugin'))
    shutil.copy2(ROOT / plugin_dir / plugin, wd / 'plugins')
    (wd / 'tools/codegen').mkdir(parents=True)
    shutil.copy2(ROOT / 'tools/codegen/deps-cp.txt', wd / 'tools/codegen')
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        port = s.getsockname()[1]
    classes = os.pathsep.join(str(ROOT / 'java' / m / 'build/classes') for m in ('rt', 'demo'))
    argv = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port), '--bind-ip', '127.0.0.1',
            '--store-attach', str(region), '--store-area', '4', '--classes', classes,
            '--hold-seconds', str(args.seconds), '--astrium-plugins', str(wd / 'plugins')]
    if args.threads is not None:
        argv += ['--threads', str(args.threads)]
    if args.lamp_half != 1 and (not args.single or not args.lanes or not 5 <= args.lamp_half <= 200):
        raise ValueError('Periodic lamps require single-source lanes and half-period 5..200')
    if args.move_stride < 1 or args.move_offset < 0 or args.fixed_moves < 0:
        raise ValueError('Invalid fixed movement schedule')
    if args.sync and (args.players < 2 or args.seconds < 6):
        raise ValueError('--sync requires at least two observers and at least six seconds')
    env = {k:v for k,v in os.environ.items() if not k.startswith('MCCHAJIAN_')} | dict(BENCH_SYNC=str(int(args.sync)),
                            ASTRIUM_DISPOSABLE_BENCH='1', BENCH_LANES=str(args.lanes),
                            BENCH_LAMP_HALF=str(args.lamp_half), BENCH_WIRE_LENGTH=str(args.length), BENCH_BACKUP=str(int(not args.single)),
                            BENCH_MOBS=str(args.mobs), BENCH_DROPS=str(args.drops),
                            MCCHAJIAN_HOLD_TICK_CSV=str(wd / 'ticks.csv'))
    env.pop('MCCHAJIAN_HOLD_PHASES', None)
    if args.phases:
        env['MCCHAJIAN_HOLD_PHASES'] = '1'
    if args.light_profile:
        env['MCCHAJIAN_LIGHTPROP_PROFILE'] = '1'
    if args.players > 2:
        argv += ['--max-players', str(args.players), '--players', str(args.players)]
    if args.mods:
        if not args.shadow or not list(args.mods.glob('*.jar')):
            raise ValueError('Provide a pre-screened mod directory and shadow classes')
        mods = wd / 'mods'
        mods.mkdir()
        for jar in args.mods.glob('*.jar'):
            shutil.copy2(jar, mods / jar.name)
        env['MCCHAJIAN_SHADOW_CLASSES'] = str(args.shadow.resolve(strict=True))
        argv += ['--mods', str(mods), '--mc-version', '1.21.11']
    launch = subprocess.Popen
    if args.memory:
        from limited_host import LimitedHost
        from functools import partial
        launch = partial(LimitedHost, memory=args.memory, cores=args.cores)
    mem = []
    with (wd / 'host.log').open('wb') as log:
        with launch(argv, cwd=wd, env=env, stdout=log, stderr=subprocess.STDOUT) as proc:
            ps = psutil.Process(proc.pid)
            start = time.monotonic()
            peers = [Observer(port, i, proc, args.fixed_moves, args.move_stride, args.move_offset)
                     for i in range(args.players)]
            for peer in peers:
                peer.start()
            try:
                while proc.poll() is None:
                    try:
                        m = ps.memory_info()
                        io = ps.io_counters()
                        mem.append((time.monotonic()-start, m.rss, getattr(m, 'private', None), io.read_bytes, io.write_bytes))
                    except psutil.NoSuchProcess:
                        break
                    try:
                        proc.wait(timeout=.25)
                    except subprocess.TimeoutExpired:
                        if time.monotonic()-start > args.seconds+90:
                            raise
            finally:
                if proc.poll() is None:
                    proc.kill()
                proc.wait()
    for peer in peers:
        peer.join(timeout=12)
    diagnostics = dict(exitcode=proc.returncode, memory_limit_mib=args.memory,
                       cores=args.cores if args.memory else None,
                       peak_commit_mib=round(proc.peak/2**20, 2) if args.memory else None,
                       lite=env.get('ASTRIUM_LITE')=='1',
                       peers=[dict(error=p.error, ready=bool(p.ready), **p.stats) for p in peers])
    (wd/'diagnostics.json').write_text(json.dumps(diagnostics,indent=2))
    for peer in peers:
        if (peer.is_alive() or peer.error or not peer.ready or peer.end-peer.ready < args.seconds*.75
                or not peer.stats['move_packets'] or not peer.stats['blocks']):
            raise RuntimeError(f'PLAY mismatch: {peer.error} {peer.stats}')
    if peers:
        ids = {p.entity_id for p in peers}
        if None in ids or len(ids) != len(peers):
            raise RuntimeError(f'Unexpected Join Game IDs {ids}')
        for peer in peers:
            if args.fixed_moves and (peer.stats['moves'] != args.fixed_moves or
                                     any(n != args.fixed_moves for n in peer.move_counts.values())):
                raise RuntimeError(f'Fixed move mismatch {peer.entity_id}: {peer.stats} {peer.move_counts}')
            if set(peer.move_counts) != ids - {peer.entity_id}:
                raise RuntimeError(f'Incomplete movement coverage for {peer.entity_id}: {peer.move_counts}')
    text = (wd / 'host.log').read_text(encoding='utf-8', errors='replace')
    match = re.search(r'\[mixed\] frames=(\d+) updates=(\d+) aged=(\d+) hash=(\w+) errors=(\d+)', text)
    if proc.returncode or 'G1-OK' not in text or not match or '[tick-guard]' in text:
        raise RuntimeError('Invalid run, inspect host.log')
    if args.mods and (not re.search(r'\[mod\] summary .*initialized=[1-9]\d* failed=0 jar-errors=0', text)
                      or '[mod] FAILED' in text or '[mod] ERROR' in text):
        raise RuntimeError('Incomplete mod initialization, reject timing')
    frames, updates, aged, digest, errors = match.groups()
    with (wd / 'ticks.csv').open() as f:
        rows = list(csv.DictReader(f))
    if args.sync:
        rows = [r for r in rows if int(r['tick']) >= 100]
        if len({p.stream.digest() for p in peers}) != 1:
            raise ValueError('Observers received different ordered block streams')
    if (int(errors) or int(frames) != (0 if args.sync else 40)+len(rows) or int(updates) != args.mobs*int(frames)
            or (args.drops and int(aged) < args.drops*(int(frames)-2)) or not rows):
        raise RuntimeError(f'Load mismatch: {match.group()} samples={len(rows)}')
    ticks = [int(row['tick']) for row in rows]
    if any(b != a+1 for a,b in zip(ticks,ticks[1:])):
        raise RuntimeError('Missing tick samples')
    elapsed_ns = int(rows[-1]['start_ns']) - int(rows[0]['start_ns'])
    rate = (len(rows)-1)*1e9/elapsed_ns if elapsed_ns>0 else None
    work = [int(row['work_ns'])/1e6 for row in rows]
    def stats(values):
        ordered = sorted(values)
        return {f'p{p}': round(ordered[math.ceil(len(values)*p/100)-1], 5) for p in (50,95,99,100)}
    if 'pending queue FULL' in text or 'spawn FAILED' in text:
        raise RuntimeError('Lost network updates')
    steady = [m for m in mem if mem[-1][0]-args.seconds+3 <= m[0] <= mem[-1][0]-1]
    metrics = {}
    if len(steady) >= 2:
        metrics = dict(read_B=steady[-1][3]-steady[0][3], write_B=steady[-1][4]-steady[0][4],
                       duration_s=round(steady[-1][0]-steady[0][0],2), rss_mib=stats([m[1]/2**20 for m in steady]))
    phases = {}
    if args.phases:
        keys = ('store_ns','blocks_ns','flush_ns','plugins_ns','java_ns','net_ns','tail_ns')
        for row in rows:
            values = [int(row[k]) for k in keys]
            if min(values) < 0 or sum(values) != int(row['work_ns']):
                raise ValueError('Invalid phase timing')
        phases = {k:stats([int(row[k])/1e6 for row in rows]) for k in keys}
    counters = re.search(r'\[mixed\].* wire=(\d+) evals=(\d+)', text)
    switches = (int(frames) - 1 + args.lamp_half - 1) // args.lamp_half
    if not counters or (args.lanes and int(counters[1]) < args.lanes * switches):
        raise RuntimeError('Missing redstone activity')
    lamp_counts = None
    if args.lamp_half > 1:
        counts = re.findall(r'\[lamp-check\] half=(\d+) checked=(\d+) lit=(\d+)', text)
        expected = sum(t % (2*args.lamp_half) < args.lamp_half+4 for t in range(int(frames)-1)) * args.lanes
        if len(counts)!=1 or tuple(map(int, counts[0])) != (args.lamp_half, (int(frames)-1)*args.lanes, expected):
            raise RuntimeError(f'Lamp state check missing or failed: {counts}')
        lamp_counts = dict(half=args.lamp_half, checked=int(counts[0][1]), lit=expected)
    roof = re.findall(r'\[roof\] checked=(\d+) edges=(\d+)', text)
    roof_stress = re.findall(r'\[roof-stress\] checked=(\d+) edges=(\d+)', text)
    if args.roof_churn:
        patterns = [0] + [(n * 37) & 127 for n in range(1, (int(frames)+7)//8 + 1)]
        edges = sum((a ^ b).bit_count() for a, b in zip(patterns, patterns[1:]))
        if roof != [(str(7*(int(frames)-1)), str(edges))] or roof_stress:
            raise RuntimeError(f'Missing roof validation: {roof}')
    elif args.roof_stress:
        edges = 16 * ((int(frames) + 9) // 10)
        if roof_stress != [(str(16*(int(frames)-1)), str(edges))] or roof:
            raise RuntimeError(f'Missing roof-stress validation: {roof_stress}')
    elif roof or roof_stress:
        raise RuntimeError('Unexpected roof plugin')
    result = dict(roof=roof, roof_stress=roof_stress, lamp_counts=lamp_counts, limits={k:v for k,v in diagnostics.items() if k!='peers'},
                  tps=round(rate,3) if rate else None, samples=len(rows), command=argv, lanes=args.lanes, mobs=args.mobs, drops=args.drops, frames=int(frames),
                  phase_ms={key[:-3]:v for key,v in phases.items()}, steady_io=metrics, players=[dict(p.stats) for p in peers],
                  moves_by_receiver={p.entity_id:dict(p.move_counts) for p in peers},
                  light_by_receiver={p.entity_id:p.light_frames for p in peers},
                  wire_dedup_requested=env.get('ASTRIUM_LITE_WIRE_DEDUP')=='1',
                  fixed_moves=args.fixed_moves, move_stride=args.move_stride, move_offset=args.move_offset,
                  sync=args.sync, block_streams=[p.stream.hexdigest() for p in peers],
                  block_patterns=[sorted(p.blocks) for p in peers],
                  trimmed_ms=stats(work[60:-20]) if len(work)>80 else None,
                  length=args.length, single=args.single, writes=int(counters[1]), evals=int(counters[2]),
                  sampled_read_bytes=mem[-1][3]-mem[0][3], sampled_write_bytes=mem[-1][4]-mem[0][4],
                  entity_health_updates=int(updates), aged_samples=int(aged), state_hash=digest,
                  work_ms=stats(work), over50=sum(t>50 for t in work), first_ms=stats(work[:100]),
                  last_ms=stats(work[-100:]), peak_rss_mib=round(max(m[1] for m in mem)/2**20,2),
                  memory_samples=mem, sha256={p.name:hashlib.sha256(p.read_bytes()).hexdigest()
                      for p in (host, host.parent/bridge, wd/'plugins'/plugin)})
    (wd/'result.json').write_text(json.dumps(result, indent=2), encoding='utf-8')
    print({k:v for k,v in result.items() if k not in ('memory_samples','sha256','command','block_patterns','light_by_receiver')}, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--region', type=Path, required=True)
    parser.add_argument('--length', type=int, choices=range(2,16), default=12)
    parser.add_argument('--single', action='store_true', help='Single source with lamp; fail on any dropped updates')
    parser.add_argument('--sync', action='store_true', help='Start load at tick 100; compare complete block streams')
    parser.add_argument('--phases', action='store_true')
    parser.add_argument('--lamp-half', type=int, default=1, help='Ticks per power state: 1 or 5..200 with --single')
    parser.add_argument('--roof-churn', action='store_true', help='Use separate -RoofChurn plugin with seven independently powered lamps')
    parser.add_argument('--roof-stress', action='store_true', help='Use separate -RoofStress plugin with 16 synchronized fixed-roof lamps')
    parser.add_argument('--light-profile', action='store_true', help='Collect native light rebuild and send times')
    parser.add_argument('--players', type=int, choices=[0,*range(2,65)], default=0)
    parser.add_argument('--fixed-moves', type=int, default=0, help='Issue N moves driven by the block stream')
    parser.add_argument('--move-stride', type=int, default=24, help='Block packets per fixed step')
    parser.add_argument('--move-offset', type=int, default=0, help='Initial block packets before fixed steps')
    parser.add_argument('--seconds', type=int, default=30)
    parser.add_argument('--threads', type=int)
    parser.add_argument('--memory', type=int, help='Windows job commit limit (MiB)')
    parser.add_argument('--cores', type=int, default=4)
    parser.add_argument('--mods', type=Path)
    parser.add_argument('--shadow', type=Path)
    parser.add_argument('--lanes', type=int, default=24)
    parser.add_argument('--mobs', type=int, default=48)
    parser.add_argument('--drops', type=int, default=120)
    run(parser.parse_args())
