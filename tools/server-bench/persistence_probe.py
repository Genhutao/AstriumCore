#!/usr/bin/env python3
"""Headless persistence/reconnect probe: player data, world block writeback, gamemode."""
from __future__ import annotations

import argparse
import gzip
import io
import json
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import (Bot, free_port, item_id, offline_uuid, parse_sync_pos, read_vi, struct,
                              vi, unpack_block_pos)


def nbt_read(path: Path):
    def rd(fmt, f):
        return struct.unpack('>' + fmt, f.read(struct.calcsize('>' + fmt)))[0]

    def rstr(f):
        n = rd('H', f)
        return f.read(n).decode('utf8', errors='replace')

    def rp(f, t):
        if t == 1:
            return f.read(1)[0]
        if t == 2:
            return rd('h', f)
        if t == 3:
            return rd('i', f)
        if t == 4:
            return rd('q', f)
        if t == 5:
            return rd('f', f)
        if t == 6:
            return rd('d', f)
        if t == 7:
            n = rd('i', f)
            return f.read(n)
        if t == 8:
            return rstr(f)
        if t == 9:
            et = f.read(1)[0]
            n = rd('i', f)
            return [rp(f, et) for _ in range(n)]
        if t == 10:
            d = {}
            while True:
                tt = f.read(1)[0]
                if tt == 0:
                    return d
                name = rstr(f)
                d[name] = rp(f, tt)
        if t == 11:
            n = rd('i', f)
            return [rd('i', f) for _ in range(n)]
        if t == 12:
            n = rd('i', f)
            return [rd('q', f) for _ in range(n)]
        raise ValueError('nbt tag')

    raw = gzip.decompress(path.read_bytes())
    f = io.BytesIO(raw)
    tt = f.read(1)[0]
    rstr(f)
    return rp(f, tt)


def parse_inventory(body: bytes):
    """Parse Container Set Content(0x12): windowId, stateId, count, ItemStack[]."""
    off = 0
    wid, off = read_vi(body, off)
    state, off = read_vi(body, off)
    count, off = read_vi(body, off)
    slots = []
    for i in range(count):
        if off >= len(body):
            break
        c, off = read_vi(body, off)
        if c == 0:
            slots.append((i, 0, 0))
            continue
        item_id_v, off = read_vi(body, off)
        added, off = read_vi(body, off)
        removed, off = read_vi(body, off)
        slots.append((i, item_id_v, c))
        # component payloads: cannot skip generically; stop here for component items.
        if added or removed:
            break
    return {'window': wid, 'state': state, 'count': count, 'slots': slots}


def run_host(host: Path, cwd: Path, world: Path, plugins: Path | None, port: int,
             seconds: int, ops: Path, log_name: str = 'host.log'):
    classes = f"{Path(__file__).resolve().parents[2]}/java/rt/build/classes;" \
              f"{Path(__file__).resolve().parents[2]}/java/demo/build/classes"
    cmd = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(seconds), '--classes', classes,
           '--max-players', '8']
    if plugins:
        cmd += ['--plugins', str(plugins)]
    env = {k: v for k, v in os.environ.items() if not k.startswith('MCCHAJIAN_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(ops)
    (cwd / 'tools/codegen').mkdir(parents=True, exist_ok=True)
    (cwd / 'tools/codegen/deps-cp.txt').write_bytes(
        (Path(__file__).resolve().parents[2] / 'tools/codegen/deps-cp.txt').read_bytes())
    log = (cwd / log_name).open('wb')
    proc = subprocess.Popen(cmd, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT)
    return proc, log


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, required=True)
    ap.add_argument('--region', type=Path, required=True)
    ap.add_argument('--plugins', type=Path)
    ap.add_argument('--world-probe-jar', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--seconds', type=int, default=15)
    args = ap.parse_args()
    root = Path(__file__).resolve().parents[2]
    out = args.out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(args.region, world / 'region')
    for name in ('level.dat', 'data'):
        src = args.region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    pdir = out / 'plugins'
    pdir.mkdir()
    if args.plugins:
        for jar in args.plugins.glob('*.jar'):
            if jar.name != 'WorldHashProbe.jar':
                (pdir / jar.name).write_bytes(jar.read_bytes())
    ops = out / 'ops.json'
    ops.write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=offline_uuid('ProbeA'))),
                                'name': 'ProbeA', 'level': 4,
                                'bypassesPlayerLimit': False}]), encoding='utf8')
    result = {'checks': {}}
    failed = []

    # ---- host 1: place persistent REDSTONE_BLOCK, set survival, leave ----
    port = free_port()
    proc, log = run_host(args.host, out, world, pdir, port, args.seconds, ops, 'host1.log')
    log.close()
    bot = None
    try:
        for _ in range(80):
            try:
                bot = Bot(port, 1, 'ProbeA', result)
                bot.start()
                if bot.ready.wait(3):
                    break
                if bot.error and '正在启动' in bot.error:
                    bot.close()
                    time.sleep(0.15)
                    continue
                raise RuntimeError('join failed: ' + str(bot.error))
            except OSError:
                time.sleep(0.15)
        else:
            raise RuntimeError('host1 not ready')
        time.sleep(0.8)
        bot.command('tp 8.5 -59 8.5')
        bot.wait_text('Teleported', 4.0)
        time.sleep(0.25)
        bot.move(8.5, -59.0, 8.5)
        time.sleep(0.35)
        bot.creative_slot(36, 1, item_id('REDSTONE_BLOCK'))
        time.sleep(0.35)
        st = len(bot.packets)
        bot.use_item_on(8, -60, 8, 1, 1)
        placed = None
        end = time.time() + 2
        while time.time() < end:
            for p in bot.packets[st:]:
                if p[0] == 0x08:
                    x, y, z = unpack_block_pos(struct.unpack('>q', p[1][:8])[0])
                    state, _ = read_vi(p[1], 8)
                    if (x, y, z) == (8, -59, 8) and state != 0:
                        placed = state
            if placed is not None:
                break
            time.sleep(0.05)
        result['placed_state'] = placed
        result['checks']['host1_place'] = placed is not None
        st = len(bot.packets)
        bot.command('gamemode survival')
        bot.wait_text('Survival', 4.0)
        time.sleep(0.3)
        result['checks']['host1_gamemode_survival'] = any(
            p[0] == 0x3E and (p[1][0] & 0x08) == 0 for p in bot.packets[st:])
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc.wait(timeout=args.seconds + 15)
    result['host1_exit'] = proc.returncode

    # ---- parse playerdata written by host 1 ----
    uuid_a = str(uuid.UUID(bytes=offline_uuid('ProbeA')))
    pdat = world / 'playerdata' / (uuid_a + '.dat')
    result['playerdata_exists'] = pdat.exists()
    if pdat.exists():
        nbt = nbt_read(pdat)
        result['playerdata'] = {'Pos': nbt.get('Pos'), 'Inventory': nbt.get('Inventory'),
                                'playerGameType': nbt.get('playerGameType'),
                                'Health': nbt.get('Health')}
        pos = nbt.get('Pos') or [0, 0, 0]
        inv = nbt.get('Inventory') or []
        result['checks']['playerdata_pos'] = (abs(pos[0] - 8.5) < 0.01 and
                                              abs(pos[1] - (-59.0)) < 0.01 and
                                              abs(pos[2] - 8.5) < 0.01)
        result['checks']['playerdata_inventory'] = any(
            it.get('id') == 'minecraft:redstone_block' and it.get('count') == 1 for it in inv)
        result['checks']['playerdata_gamemode'] = nbt.get('playerGameType') == 0

    # ---- world hash after writeback: run WorldHashProbe plugin ----
    wdir = out / 'world-hash'
    wdir.mkdir()
    wp = wdir / 'plugins'
    wp.mkdir()
    (wp / 'WorldHashProbe.jar').write_bytes(args.world_probe_jar.read_bytes())
    port = free_port()
    proc2, log2 = run_host(args.host, wdir, world, wp, port, 3, ops)
    log2.close()
    proc2.wait(timeout=40)
    whash_log = (wdir / 'host.log').read_text(encoding='utf8', errors='replace')
    m = re.search(r'\[whash\] blocks=(\d+) fnv=(0x[0-9A-Fa-f]+)', whash_log)
    result['world_after'] = {'blocks': int(m.group(1)) if m else None,
                             'fnv': m.group(2) if m else None}
    # Original fixture hash evidence from the same probe (4x4 region).
    result['checks']['world_writeback_hash_changed'] = bool(
        m and m.group(2).lower() != '0x993b81bcc9028257')

    # ---- host 2: reconnect; saved position/inventory/gamemode must be restored ----
    port = free_port()
    proc3, log3 = run_host(args.host, out, world, pdir, port, args.seconds, ops, 'host2.log')
    log3.close()
    bot = None
    try:
        for _ in range(80):
            try:
                bot = Bot(port, 1, 'ProbeA', result)
                bot.start()
                if bot.ready.wait(3):
                    break
                if bot.error and '正在启动' in bot.error:
                    bot.close()
                    time.sleep(0.15)
                    continue
                raise RuntimeError('reconnect failed: ' + str(bot.error))
            except OSError:
                time.sleep(0.15)
        else:
            raise RuntimeError('host2 not ready')
        time.sleep(0.8)
        syncs = [list(parse_sync_pos(p[1])[1:]) for p in bot.packets if p[0] == 0x46]
        result['reconnect_sync'] = syncs
        result['checks']['reconnect_position'] = any(
            abs(x - 8.5) < 0.01 and abs(y - (-59.0)) < 0.01 and abs(z - 8.5) < 0.01
            for x, y, z in syncs)
        abil = [p[1][0] for p in bot.packets if p[0] == 0x3E]
        result['abilities_flags'] = abil
        result['checks']['reconnect_survival_gamemode'] = bool(abil) and (abil[0] & 0x08) == 0
        inv_frames = [parse_inventory(p[1]) for p in bot.packets if p[0] == 0x12]
        result['reconnect_inventory'] = inv_frames[:1]
        result['checks']['reconnect_inventory'] = any(
            any(slot[1] == item_id('REDSTONE_BLOCK') and slot[2] == 1 for slot in f['slots'])
            for f in inv_frames)
        bot.close()
        bot = None
    finally:
        if bot is not None:
            bot.close()
        proc3.wait(timeout=args.seconds + 15)
    result['host2_exit'] = proc3.returncode
    failed = [k for k, v in result['checks'].items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print(json.dumps(result, ensure_ascii=False))
    return 0 if not failed else 1


if __name__ == '__main__':
    sys.exit(main())
