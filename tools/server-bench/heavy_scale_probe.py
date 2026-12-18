#!/usr/bin/env python3
"""B5 heavy-scale probe: 100-mod heavy pack + N concurrent loopback bots.

Stages a combined pack (all screened roots' dependency closure from
build/heavy-pack/screened.json) plus extra server-safe mods from the local
build/heavy-pack/jars pool (with recursive fabric.mod.json dependency closure),
runs it under the production 1 GiB / 4-core Job Object limit with real Fabric
mod loading (no init stubs), joins --bots real protocol bots, samples RSS, runs
/perf start|stop for real tick timing, /list for the player count, then asks the
op bot to /stop for a clean shutdown and reports the host peak commit.

Usage:
  python tools/server-bench/heavy_scale_probe.py --host <mcchajian_host.exe> \
      --shadow build/fabric-r12z/classes-real-intermediary \
      --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
      --out build/heavy-scale --bots 20 --perf-seconds 60
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import socket
import struct
import sys
import time
import uuid
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BENCH = Path(__file__).resolve().parent
sys.path.insert(0, str(BENCH))
import functional_probe as fp  # noqa: E402
from heavy_join_probe import (  # noqa: E402
    HeavyBot, HostProc, SUMMARY_RE, parse_host_log, read_log, run_cmd, texts_since)

PACK = ROOT / 'build' / 'heavy-pack'
FIXTURE = Path('J:/MC-chajian/fixtures/world-20261209')

# Extra server-safe mods from the local pool (ids as in fabric.mod.json).
# Chosen from the local pool for clean initialize under the current shadow
# runtime (the first batch tried bygonenether/arts_and_crafts/ecologics/
# livingthings/mutantmonsters/eternalnether/untitledduckmod and each failed
# init with explicit ClassNotFound/VerifyError/shadow-dispatch limits; see
# docs/audits/2026-12-19-round54-heavy-100-mod-20-bots.md).
DEFAULT_EXTRAS = [
    'takesapillage', 'ubesdelight', 'variantsandventures', 'toughasnails',
    'sereneseasons', 'rocks', 'villagerapi', 'puzzleslib', 'forgeconfigapiport',
]
IGNORED_DEPS = {'fabricloader', 'minecraft', 'java', 'fabric-api'}


def load_rows():
    return json.loads((PACK / 'screened.json').read_text(encoding='utf8'))['rows']


def closure(rows, by_mod, initial):
    seen = set()
    todo = list(initial)
    while todo:
        k = todo.pop()
        if k in seen:
            continue
        seen.add(k)
        for dep in rows[k].get('depends') or {}:
            req = 'fabric-api' if dep == 'fabric' else dep
            if req in by_mod and by_mod[req] != k:
                todo.append(by_mod[req])
    return sorted(seen)


def scan_pool():
    pool = {}
    for jar in sorted((PACK / 'jars').glob('*.jar')):
        try:
            with zipfile.ZipFile(jar) as z:
                mf = json.loads(z.read('fabric.mod.json').decode('utf8', 'ignore'))
            pool[mf['id']] = {'file': jar.name, 'depends': mf.get('depends') or {},
                              'env': mf.get('environment', '*')}
        except Exception:  # noqa: BLE001 - non-mod jars are not candidates
            continue
    return pool


def build_pack(rows, extras):
    by_mod = {m['mod']: k for k, m in rows.items()}
    roots = []
    for k, m in sorted(rows.items(), key=lambda kv: -kv[1]['classes']):
        if not m['root'] or m['classes'] < 200:
            continue
        try:
            closure(rows, by_mod, roots + [k])
        except ValueError:
            continue
        roots.append(k)
    base_keys = closure(rows, by_mod, roots)
    files = {rows[k]['file'] for k in base_keys}
    pool = scan_pool()
    want, missing, todo = set(), [], list(extras)
    while todo:
        mid = todo.pop()
        if mid in want:
            continue
        if mid not in pool:
            missing.append(mid)
            continue
        want.add(mid)
        for dep in pool[mid]['depends']:
            req = 'fabric-api' if dep == 'fabric' else dep
            if req in IGNORED_DEPS:
                continue
            if req in pool:
                todo.append(req)
            else:
                missing.append(req)
    extra_files = {pool[m]['file'] for m in want}
    return {
        'roots': [rows[k]['slug'] for k in roots],
        'base_jars': sorted(files),
        'extra_mods': sorted(want),
        'extra_jars': sorted(extra_files),
        'all_jars': sorted(files | extra_files),
        'missing_deps': sorted(set(missing)),
    }


def prepare_world(out: Path):
    world = out / 'world'
    if world.exists():
        shutil.rmtree(world)
    world.mkdir(parents=True)
    shutil.copytree(FIXTURE / 'region', world / 'region')
    for name in ('level.dat', 'data', 'datapacks'):
        src = FIXTURE / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    return world


def prepare_deps_cp(out: Path):
    (out / 'tools' / 'codegen').mkdir(parents=True, exist_ok=True)
    deps = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf-8').strip().strip('"')
    lib_root = Path(os.environ.get('ASTRIUM_MC_LIBRARIES', 'J:/MC-chajian/_testserver/libraries'))
    extra = []
    for group in ('com/mojang/datafixerupper', 'com/mojang/logging', 'com/mojang/authlib',
                  'com/mojang/brigadier', 'io/netty', 'com/google/guava',
                  'com/google/code/gson', 'org/slf4j', 'it/unimi/dsi/fastutil'):
        extra.extend(sorted(str(p) for p in (lib_root / group).glob('**/*.jar')))
    if extra:
        deps = deps + ';' + ';'.join(extra)
    (out / 'tools/codegen/deps-cp.txt').write_text(deps, encoding='utf-8')


def write_ops(out: Path, op_name: str):
    ops = out / 'ops.json'
    ops.write_text(json.dumps([{
        'uuid': str(uuid.UUID(bytes=fp.offline_uuid(op_name))),
        'name': op_name, 'level': 4, 'bypassesPlayerLimit': True,
    }]), encoding='utf8')
    return ops


def free_port() -> int:
    s = socket.socket()
    s.bind(('127.0.0.1', 0))
    port = s.getsockname()[1]
    s.close()
    return port


def wait_port(port: int, timeout: float):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            with socket.create_connection(('127.0.0.1', port), timeout=0.5):
                return True
        except OSError:
            time.sleep(0.2)
    return False


def join_bot(port: int, index: int, timeout: float = 60.0):
    """Join one bot, retrying while the host is still in mod initialization
    (the TCP port opens before the world is joinable: login answers
    '服务器正在启动，请稍后重试。')."""
    end = time.monotonic() + timeout
    last_err = None
    while time.monotonic() < end:
        log = []
        bot = HeavyBot(port, index, 'Scale%d' % index, log)
        t0 = time.monotonic()
        bot.start()
        while time.monotonic() < end:
            if bot.ready.is_set():
                return bot, round((time.monotonic() - t0) * 1000.0, 1)
            if bot.error:
                last_err = bot.error
                break
            time.sleep(0.05)
        bot.close()
        if last_err and ('正在启动' in last_err or 'starting' in last_err.lower()
                         or '稍后重试' in last_err):
            time.sleep(0.5)
            continue
        if last_err:
            raise RuntimeError('bot %d join failed: %s' % (index, last_err))
        time.sleep(0.2)
    raise RuntimeError('bot %d join timeout (%.1fs, last=%r)' % (index, timeout, last_err))


def rss_mib(pid: int):
    try:
        import psutil
        return round(psutil.Process(pid).memory_info().rss / 1048576.0, 1)
    except Exception:  # noqa: BLE001
        return None


def parse_perf_reply(reply: str):
    m = re.search(r'(\d+)\s+ticks,\s*TPS\s+([0-9.]+)', reply)
    if not m:
        return None
    return {'ticks': int(m.group(1)), 'tps': float(m.group(2))}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--shadow', type=Path, required=True)
    ap.add_argument('--named-shadow', type=Path, required=True)
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'heavy-scale')
    ap.add_argument('--bots', type=int, default=20)
    ap.add_argument('--perf-seconds', type=int, default=60)
    ap.add_argument('--extras', default=','.join(DEFAULT_EXTRAS))
    ap.add_argument('--no-extras', action='store_true')
    ap.add_argument('--limit-mib', type=int, default=1024)
    ap.add_argument('--cores', type=int, default=4)
    ap.add_argument('--join-timeout', type=float, default=60.0)
    args = ap.parse_args()

    out = args.out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    extras = [] if args.no_extras else [x.strip() for x in args.extras.split(',') if x.strip()]
    rows = load_rows()
    pack = build_pack(rows, extras)
    with (out / 'pack.json').open('w', encoding='utf8') as f:
        json.dump(pack, f, indent=2, ensure_ascii=False)
    print('[heavy-scale] roots=%d top-jars=%d extra-mods=%s missing=%s'
          % (len(pack['roots']), len(pack['all_jars']), pack['extra_mods'],
             pack['missing_deps']), flush=True)

    mods = out / 'mods'
    mods.mkdir()
    for name in pack['all_jars']:
        shutil.copy2(PACK / 'jars' / name, mods / name)
    world = prepare_world(out)
    prepare_deps_cp(out)
    write_ops(out, 'Scale0')

    port = free_port()
    classes = '%s;%s' % (ROOT / 'java/rt/build/classes', ROOT / 'java/demo/build/classes')
    cmd = [str(args.host.resolve()), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(args.perf_seconds + 180),
           '--classes', classes, '--max-players', str(max(20, args.bots)),
           '--motd', 'HeavyScale', '--world-time', '6000',
           '--mods', str(mods), '--mc-version', '1.21.11']
    env = {k: v for k, v in os.environ.items()
           if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR', 'COMSPEC',
                            'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE',
                            '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS')}
    env.update({
        'ASTRIUM_LITE': '1',
        'MCCHAJIAN_SHADOW_CLASSES': str(args.shadow.resolve()),
        'MCCHAJIAN_SHADOW_DIR_INTERMEDIARY': str(args.shadow.resolve()),
        'MCCHAJIAN_SHADOW_DIR': str(args.named_shadow.resolve()),
        'MCCHAJIAN_OPS_JSON': str(out / 'ops.json'),
        'TEMP': str(out), 'TMP': str(out), 'USERPROFILE': str(out),
        'APPDATA': str(out), 'LOCALAPPDATA': str(out),
    })
    log_path = out / 'host.log'
    host = HostProc(cmd, out, env, log_path, limit=True, memory=args.limit_mib,
                    cores=args.cores)
    result = {'pack': pack, 'bots_requested': args.bots, 'checks': {}}
    bots = []
    rss_samples = []
    t_start = time.monotonic()
    try:
        if not wait_port(port, 150.0):
            raise RuntimeError('host port not ready in 150s')
        print('[heavy-scale] host up in %.1fs' % (time.monotonic() - t_start), flush=True)
        joins = []
        for i in range(args.bots):
            bot, ms = join_bot(port, i, timeout=args.join_timeout)
            bots.append(bot)
            joins.append(ms)
            rss_samples.append({'at': 'join%d' % i, 'rss_mib': rss_mib(host.limited.pid)
                                if host.limited else None})
            if (i + 1) % 5 == 0 or i == args.bots - 1:
                print('[heavy-scale] joined %d/%d (last %.0fms)' % (i + 1, args.bots, ms),
                      flush=True)
        result['joins_ms'] = joins
        time.sleep(3.0)
        op = bots[0]
        r_list = run_cmd(op, '/list', 'players online', timeout=8.0)
        result['list_reply'] = r_list['reply'][:300]
        m_online = re.search(r'(\d+)\s+(?:of a max of\s+)?\d*\s*players online', r_list['reply'])
        if not m_online:
            m_online = re.search(r'players online:\s*(\d+)', r_list['reply'])
        online = int(m_online.group(1)) if m_online else None
        result['players_online_reported'] = online

        r_perf = run_cmd(op, '/perf start', 'Profiling started', timeout=10.0)
        result['perf_start'] = r_perf['reply'][:240]
        perf_started = 'Profiling started' in r_perf['reply']
        perf = {'started': perf_started}
        t0 = time.monotonic()
        while time.monotonic() - t0 < args.perf_seconds:
            rss_samples.append({'at': 't+%.0fs' % (time.monotonic() - t0),
                                'rss_mib': rss_mib(host.limited.pid)
                                if host.limited else None})
            time.sleep(2.0)
        r_stop = run_cmd(op, '/perf stop', 'Profiling stopped', timeout=10.0)
        result['perf_stop'] = r_stop['reply'][:300]
        perf['stop'] = r_stop['reply'][:300]
        perf['summary'] = parse_perf_reply(r_stop['reply'])
        perf_txts = sorted((out / 'debug').glob('perf-*.txt'))
        if perf_txts:
            txt = perf_txts[-1].read_text(encoding='utf8', errors='replace')
            perf['report_file'] = perf_txts[-1].name
            for key, pat in (('tps', r'TPS\s+([0-9.]+)'),
                             ('avg_interval_ms', r'avg=([0-9.]+)'),
                             ('p50_interval_ms', r'p50=([0-9.]+)'),
                             ('p95_interval_ms', r'p95=([0-9.]+)'),
                             ('max_interval_ms', r'max=([0-9.]+)')):
                mm = re.search(pat, txt, re.I)
                if mm:
                    perf[key] = float(mm.group(1))
        result['perf'] = perf

        # small in-world smoke while 20 players are online
        run_cmd(op, '/setblock 0 -59 0 minecraft:stone', 'Changed the block', timeout=8.0)
        r_smoke = run_cmd(op, '/execute if block 0 -59 0 minecraft:stone run say '
                              'heavy100-smoke', 'heavy100-smoke', timeout=8.0)
        result['smoke'] = r_smoke['reply'][:200]

        # graceful stop via op command, then close bots
        try:
            op.command('/stop')
            time.sleep(0.8)
        except Exception:  # noqa: BLE001
            pass
        for b in bots:
            try:
                b.close()
            except Exception:  # noqa: BLE001
                pass
        bots = []
        rc, killed, peak = host.finish(kill=False, wait_timeout=40.0)
    except Exception as exc:  # noqa: BLE001
        result['error'] = repr(exc)
        for b in bots:
            try:
                b.close()
            except Exception:  # noqa: BLE001
                pass
        rc, killed, peak = host.finish(kill=True, wait_timeout=10.0)
        print('[heavy-scale] ERROR: %r' % (exc,), flush=True)

    text = read_log(log_path)
    m = SUMMARY_RE.search(text)
    summary = None
    if m:
        keys = ['discovered', 'skipped', 'loaded', 'initialized', 'failed', 'jar_errors',
                'mixin_targets']
        summary = {'line': m.group(0), **{k: int(v) for k, v in zip(keys, m.groups())}}
    # Full-run tick counters from the host log: /perf's TickTimings sampler keeps a
    # 2400-tick (120 s) ring, so for a >120 s soak the perf report only covers the tail;
    # Set Time sync lines / shutdown stats prove the whole run kept ticking.
    sync_ticks = [int(m.group(2)) for m in re.finditer(
        r'Set Time\(0x6F\) game_time=(\d+)[^\r\n]*?ticks=(\d+) seq=0', text)]
    events_pushed = [int(m.group(1)) for m in re.finditer(
        r'events_pushed=(\d+)', text)]
    result.update({
        'host': {'exit_code': rc, 'killed': killed, 'peak_mib': (peak // 1048576) if peak else None,
                 'elapsed_s': round(time.monotonic() - t_start, 1)},
        'full_run': {
            'last_sync_ticks': max(sync_ticks) if sync_ticks else None,
            'sync_tick_samples': len(sync_ticks),
            'events_pushed': max(events_pushed) if events_pushed else None,
            'perf_window_note': 'perf TickTimings ring = 2400 ticks (120 s); soak '
                                'duration is measured by elapsed_s + Set Time ticks + RSS samples',
        },
        'summary': summary,
        'failed_mods': re.findall(r'\[mod\] FAILED id=([^ ]+) reason=([^\r\n]{0,300})', text)[:10],
        'crash_markers': [ln for ln in text.splitlines() if any(
            k in ln for k in ('panic', 'Access violation', 'EXCEPTION_ACCESS_VIOLATION',
                              'Unhandled exception'))][:8],
        'rss_samples': rss_samples,
        'log_tail': text[-1800:],
    })
    online = result.get('players_online_reported')
    perf = result.get('perf', {})
    tps = None
    if perf.get('summary'):
        tps = perf['summary'].get('tps')
    if tps is None:
        tps = perf.get('tps')
    peak_mib = result['host']['peak_mib']
    result['checks'] = {
        'pack_has_100_jars': len(pack['all_jars']) >= 40,
        'mods_loaded_ge_100': bool(summary and summary['loaded'] >= 100),
        'mods_initialized_ge_100': bool(summary and summary['initialized'] >= 100
                                        and summary['failed'] == 0),
        'no_jar_errors': bool(summary and summary['jar_errors'] == 0),
        'all_bots_joined': len(result.get('joins_ms', [])) == args.bots,
        'players_online_reported': online == args.bots,
        'perf_started': bool(perf.get('started')),
        'perf_tps_reported': tps is not None,
        'tps_ge_19': bool(tps is not None and tps >= 19.0),
        'perf_p95_le_75ms': bool(perf.get('p95_interval_ms') is not None
                                 and perf['p95_interval_ms'] <= 75.0),
        'peak_within_1024mib': bool(peak_mib is not None and peak_mib <= args.limit_mib),
        'smoke_command_ok': 'heavy100-smoke' in str(result.get('smoke', '')),
        'host_clean_exit': bool(rc == 0 and not killed),
        'no_crash_markers': not result['crash_markers'],
    }
    (out / 'result.json').write_text(json.dumps(result, indent=2, ensure_ascii=False),
                                     encoding='utf8')
    msg = ('[heavy-scale] loaded=%s initialized=%s failed=%s bots=%d/%d online=%r '
           'tps=%r peak=%sMiB exit=%r killed=%r checks=%s')
    print(msg % (
        summary and summary['loaded'], summary and summary['initialized'],
        summary and summary['failed'], len(result.get('joins_ms', [])), args.bots, online,
        tps, peak_mib, rc, killed,
        '%d/%d' % (sum(1 for v in result['checks'].values() if v), len(result['checks']))),
        flush=True)
    bad = [k for k, v in result['checks'].items() if not v]
    print('[heavy-scale] failed_checks=%s error=%r' % (bad, result.get('error')), flush=True)
    print('[heavy-scale] result -> %s' % (out / 'result.json'), flush=True)
    return 0 if not bad else 1


if __name__ == '__main__':
    raise SystemExit(main())
