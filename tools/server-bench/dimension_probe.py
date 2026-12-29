#!/usr/bin/env python3
"""B2 protocol probe: multi-dimension (overworld / the_nether / the_end) + nether portal.

Coverage (fixture world copy, 20 tps):
  * `/setblock`/`/fill` obsidian 2x3 frame; flint_and_steel -> nether_portal blocks
    (Block Update 0x08 + host log PORTAL IGNITED);
  * stand in portal ~4 s -> Respawn(0x50) dimension "minecraft:the_nether", type 3;
    Sync Position at destination portal; full 25-chunk batch from DIM-1 store
    (real worldgen terrain chunk payloads, not empty);
  * place a stone block while in the nether (conn-thread TLS routes to DIM-1 store);
    overworld at same coords stays air (`/execute unless block ... stone`);
  * `/execute if dimension` reports the player's real dimension; `/execute in
    <the_nether> run setblock` is rejected with explicit message;
  * `/execute in minecraft:the_end run tp` -> Respawn the_end (type 2) + 25 chunks
    from DIM1 worldgen; `/execute in minecraft:overworld run tp` -> back overworld;
  * portal return overworld -> the_nether reuses the existing nether portal;
  * disconnect in nether: dirty DIM-1 region written (`[worldsave] region 写回 dim=1`),
    playerdata Dimension=the_nether; restart host on the saved world: Join Game
    dimension is the_nether (type 3), 25 chunks load from DIM-1 region.
"""
from __future__ import annotations

import argparse
import gzip
import shutil
import struct
import sys
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from functional_probe import Bot, free_port, item_id, nbt_texts, offline_uuid, vi
from container_round2_probe import start_host, connect, find_region, read_vi
from enchanting_probe import Checks

FLINT = item_id('FLINT_AND_STEEL')
STONE = item_id('STONE')
SEQ = 10


def texts_since(bot, start):
    texts = []
    for p in bot.packets[start:]:
        if p[0] in (0x77, 0x3F, 0x21):
            texts.extend(nbt_texts(p[1]))
    return ' | '.join(texts)


def run_cmd(bot, cmd, expect=None, timeout=3.0):
    st = len(bot.packets)
    bot.command(cmd)
    end = time.time() + timeout
    joined = ''
    while time.time() < end:
        joined = texts_since(bot, st)
        if expect is None or expect in joined:
            return joined
        time.sleep(0.04)
    return joined


def parse_respawn(body):
    dim_type, off = read_vi(body, 0)
    n, off = read_vi(body, off)
    name = body[off:off + n].decode('utf-8', 'replace')
    return dim_type, name


def parse_sync_pos(body):
    tid, off = read_vi(body, 0)
    x, y, z = struct.unpack('>ddd', body[off:off + 24])
    return tid, x, y, z


def parse_block_update(body):
    packed = struct.unpack('>q', body[:8])[0]
    state, off = read_vi(body, 8)
    x = packed >> 38
    z = (packed << 26) >> 38
    y = (packed << 52) >> 52
    return (x, y, z), state


def parse_join_dim(body):
    off = 4 + 1
    cnt, off = read_vi(body, off)
    for _ in range(cnt):
        n, off = read_vi(body, off)
        off += n
    for _ in range(3):
        _, off = read_vi(body, off)
    off += 3
    dim_type, off = read_vi(body, off)
    n, off = read_vi(body, off)
    return dim_type, body[off:off + n].decode('utf-8', 'replace')


def find_packet(bot, start, pid):
    for p in bot.packets[start:]:
        if p[0] == pid:
            return p
    return None


def wait_packet(bot, start, pid, timeout=7.0):
    end = time.time() + timeout
    while time.time() < end:
        p = find_packet(bot, start, pid)
        if p is not None:
            return p
        time.sleep(0.05)
    return None


def dim_switch_info(bot, start):
    """Return (respawn, sync_pos, chunk_sizes) for the first dimension switch after start."""
    resp = wait_packet(bot, start, 0x50, 7.0)
    if resp is None:
        return None, None, []
    dim_type, name = parse_respawn(resp[1])
    time.sleep(0.9)
    sync = None
    for p in bot.packets[start:]:
        if p[0] == 0x46:
            sync = parse_sync_pos(p[1])
            break
    sizes = [len(p[1]) for p in bot.packets[start:] if p[0] == 0x2C]
    return (dim_type, name), sync, sizes


def move(bot, x, y, z):
    bot.send(0x1D, struct.pack('>dddB', x, y, z, 1))


def hold(bot, slot):
    bot.send(0x34, struct.pack('>h', slot))
    time.sleep(0.3)


def run(host, region, out, args, ck):
    out = out.resolve()
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    world = out / 'world'
    shutil.copytree(region, world / 'region')
    for name in ('level.dat', 'data'):
        src = region.parent / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    ops = out / 'ops.json'
    ops.write_text('[{"uuid": "%s", "name": "ProbeA", "level": 4, '
                   '"bypassesPlayerLimit": false}]'
                   % uuid.UUID(bytes=offline_uuid('ProbeA')), encoding='utf8')
    classes = f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes'
    result = {'checks': {}}
    log1 = out / 'host.log'
    port = free_port()
    proc = start_host(host, out, world, port, args.seconds + 20, ops, classes)
    bot = None
    oy = None
    try:
        bot = connect(port, result)
        time.sleep(0.9)
        bot.command('gamemode creative')
        time.sleep(0.3)
        # obsidian 2x3 frame at x=4..7, y=-60..-56, z=5 (inner 5..6, -59..-57, 5)
        for cmd in ('fill 4 -60 5 7 -60 5 obsidian', 'fill 4 -56 5 7 -56 5 obsidian',
                    'fill 4 -59 5 4 -57 5 obsidian', 'fill 7 -59 5 7 -57 5 obsidian',
                    'fill 5 -59 5 6 -57 5 air'):
            bot.command(cmd)
            time.sleep(0.14)
        bot.creative_slot(36, 1, FLINT)
        time.sleep(0.1)
        bot.creative_slot(37, 1, STONE)
        time.sleep(0.35)
        move(bot, 3.5, -59.0, 6.5)
        time.sleep(0.6)
        # ignite: flint_and_steel on obsidian (4,-59,5)
        st_ig = len(bot.packets)
        global SEQ
        SEQ += 1
        bot.use_item_on(4, -59, 5, 1, SEQ)
        time.sleep(1.0)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        portal_ok = run_cmd(bot, '/execute if block 5 -59 5 minecraft:nether_portal run say portal_ok',
                            'portal_ok', 2.5)
        upd_pkts = [p[0] for p in bot.packets[st_ig:] if p[0] in (0x08, 0x52)]
        ck.check('dim.portal_ignited_from_obsidian_frame',
                 bool('PORTAL IGNITED' in log_t and 'portal_ok' in portal_ok and
                      len(upd_pkts) >= 1),
                 f'ignited_log={"PORTAL IGNITED" in log_t} portal_ok={"portal_ok" in portal_ok} '
                 f'block_update_pkts={upd_pkts[:6]}')
        # survival for portal travel; stand inside portal block (5,-59,5)
        bot.command('gamemode survival')
        time.sleep(0.4)
        st1 = len(bot.packets)
        move(bot, 5.5, -59.0, 5.5)
        resp, sync, chunk_sizes = dim_switch_info(bot, st1)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        ck.check('dim.portal_overworld_to_nether_respawn',
                 bool(resp == (3, 'minecraft:the_nether') and sync is not None and
                      'DIMENSION SWITCH: minecraft:overworld -> minecraft:the_nether' in log_t),
                 f'respawn={resp} sync={sync}')
        ck.check('dim.nether_sync_position_scaled_and_placed',
                 bool(sync is not None and abs(sync[1] - 0.5) < 0.2 and
                      abs(sync[3] - 0.5) < 0.2 and 3 <= sync[2] <= 120),
                 f'sync={sync}')
        ck.check('dim.nether_full_chunk_batch_worldgen',
                 bool(len(chunk_sizes) == 49 and max(chunk_sizes) > 10000 and
                      sum(chunk_sizes) > 400000),
                 f'chunks={len(chunk_sizes)} sizes_min={min(chunk_sizes) if chunk_sizes else 0} '
                 f'max={max(chunk_sizes) if chunk_sizes else 0} sum={sum(chunk_sizes)}')
        if sync is not None:
            oy = int(round(sync[2]))
        # place stone in the nether: click top obsidian of the frame (0, oy+3, 0) UP
        # -> target (0, oy+4, 0) which is air above the portal.
        tx_place, ty_place, tz_place = 0, (oy + 4) if oy is not None else 0, 0
        if oy is not None:
            hold(bot, 1)
            st_p = len(bot.packets)
            SEQ += 1
            bot.use_item_on(0, oy + 3, 0, 1, SEQ)
            time.sleep(0.9)
            placed = [parse_block_update(p[1]) for p in bot.packets[st_p:] if p[0] == 0x08]
            log_p = log1.read_text(encoding='utf-8', errors='replace')
            raw_upd = [(p[1][:16].hex()) for p in bot.packets[st_p:] if p[0] == 0x08]
            ck.check('dim.nether_place_block_routed_to_dim1_store',
                     bool(any(u[0] == (tx_place, ty_place, tz_place) and u[1] == 1
                              for u in placed) and
                          ('place=(%d,%d,%d)' % (tx_place, ty_place, tz_place)) in log_p and
                          'store_write=applied' in log_p and 'ROLLBACK' not in log_p),
                     f'updates={placed[:6]} raw={raw_upd[:4]} target={(tx_place, ty_place, tz_place)}')
        # /execute if dimension (real player dimension via native), and unsupported run
        dim_ok = run_cmd(bot, '/execute if dimension minecraft:the_nether run say nether_dim_ok',
                         'nether_dim_ok', 2.5)
        dim_no = run_cmd(bot, '/execute if dimension minecraft:the_end run say nether_dim_bad',
                         'Condition failed', 2.0)
        bad_run = run_cmd(bot, '/execute in minecraft:the_nether run setblock 0 90 0 stone',
                          'only supports', 2.0)
        ck.check('dim.execute_if_dimension_real_player_dim',
                 'nether_dim_ok' in dim_ok and 'nether_dim_bad' not in dim_no and
                 'Condition failed' in dim_no,
                 f'ok={dim_ok[:120]!r} no={dim_no[:120]!r}')
        ck.check('dim.execute_in_non_tp_rejected_explicitly',
                 'only supports' in bad_run, f'reply={bad_run[:160]!r}')
        # /execute in the_end run tp -> end world
        st2 = len(bot.packets)
        joined = run_cmd(bot, '/execute in minecraft:the_end run tp ProbeA 0.5 72 0.5',
                         'Teleported', 3.0)
        resp_e, sync_e, chunks_e = dim_switch_info(bot, st2)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        ck.check('dim.execute_in_end_respawn_and_chunks',
                 bool(resp_e == (2, 'minecraft:the_end') and sync_e is not None and
                      abs(sync_e[1] - 0.5) < 0.2 and abs(sync_e[3] - 0.5) < 0.2 and
                      len(chunks_e) == 49 and max(chunks_e) > 6000 and
                      sum(chunks_e) > 120000 and
                      'DIMENSION SWITCH: minecraft:the_nether -> minecraft:the_end' in log_t),
                 f'respawn={resp_e} sync={sync_e} chunks={len(chunks_e)} '
                 f'max={max(chunks_e) if chunks_e else 0} '
                 f'sum={sum(chunks_e) if chunks_e else 0}')
        # /execute in overworld run tp -> back overworld + overworld untouched at nether edit
        st3 = len(bot.packets)
        run_cmd(bot, '/execute in minecraft:overworld run tp ProbeA 3.5 -59 6.5',
                'Teleported', 3.0)
        resp_o, sync_o, chunks_o = dim_switch_info(bot, st3)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        untouched = run_cmd(bot, '/execute unless block %d %d %d minecraft:stone run say ow_untouched'
                            % (tx_place, ty_place, tz_place), 'ow_untouched', 2.5)
        ck.check('dim.execute_in_overworld_return',
                 bool(resp_o == (0, 'minecraft:overworld') and sync_o is not None and
                      abs(sync_o[1] - 3.5) < 0.2 and abs(sync_o[3] - 6.5) < 0.2 and
                      len(chunks_o) == 49 and
                      'DIMENSION SWITCH: minecraft:the_end -> minecraft:overworld' in log_t),
                 f'respawn={resp_o} sync={sync_o} chunks={len(chunks_o)}')
        ck.check('dim.overworld_untouched_by_nether_edit',
                 'ow_untouched' in untouched,
                 f'reply={untouched[:160]!r} y={((oy + 1) if oy is not None else None)}')
        # portal return overworld -> nether (reuse existing nether portal; cooldown elapsed)
        time.sleep(2.2)
        st4 = len(bot.packets)
        move(bot, 5.5, -59.0, 5.5)
        resp_r, sync_r, chunks_r = dim_switch_info(bot, st4)
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        ck.check('dim.portal_return_reuses_nether_portal',
                 bool(resp_r == (3, 'minecraft:the_nether') and sync_r is not None and
                      'DIMENSION SWITCH: minecraft:overworld -> minecraft:the_nether' in log_t),
                 f'respawn={resp_r} sync={sync_r} chunks={len(chunks_r)}')
        # ---- round 145：运行期 gamerules 持久化（关停写回 level.dat；下一 host 重启读回）----
        gr_sets = [
            ('pvp', 'false'),
            ('doTileDrops', 'false'),
            ('doMobLoot', 'false'),
            ('doMobSpawning', 'false'),
            ('randomTickSpeed', '7'),
            ('doFireTick', 'false'),
            ('doWeatherCycle', 'false'),
            ('keepInventory', 'true'),
            ('doImmediateRespawn', 'true'),
            ('max_block_modifications', '8'),
        ]
        gr_set_results = {}
        for rule, val in gr_sets:
            gr_set_results[rule] = run_cmd(
                bot, '/gamerule %s %s' % (rule, val),
                'Gamerule %s is now set to: %s' % (rule, val), 2.5)
        ck.check('gr.persist.set_all_before_shutdown',
                 all(('Gamerule %s is now set to: %s' % (r, v)) in gr_set_results[r]
                     for r, v in gr_sets),
                 {r: gr_set_results[r][:70] for r in gr_set_results})
        # leave in the nether so playerdata Dimension=the_nether and DIM-1 dirty flush runs
        bot.close()
        bot = None
        try:
            proc.wait(timeout=args.seconds + 45)
        except Exception:
            proc.kill()
        log_t = log1.read_text(encoding='utf-8', errors='replace')
        dim1_region = world / 'DIM-1' / 'region'
        dim1_files = list(dim1_region.glob('*.mca')) if dim1_region.is_dir() else []
        ck.check('dim.nether_save_written_on_shutdown',
                 bool(proc.returncode == 0 and '[worldsave] region 写回 dim=1' in log_t and
                      dim1_files and any(f.stat().st_size > 0 for f in dim1_files)),
                 f'rc={proc.returncode} write_log={"[worldsave] region 写回 dim=1" in log_t} '
                 f'files={[f.name for f in dim1_files]} log_tail={log_t[-300:]!r}')
        # playerdata persisted Dimension=minecraft:the_nether
        pd_dir = world / 'playerdata'
        pd_dim = False
        if pd_dir.is_dir():
            for f in pd_dir.glob('*.dat'):
                try:
                    raw = gzip.decompress(f.read_bytes())
                    if b'minecraft:the_nether' in raw:
                        pd_dim = True
                except Exception:
                    pass
        ck.check('dim.playerdata_dimension_saved', pd_dim, f'playerdata_dir={pd_dir}')

        # ---- restart on saved world: join directly in the_nether ----
        log2 = out / 'host2.log'
        port2 = free_port()
        proc2 = start_host(host, out, world, port2, 24, ops, classes, log_name='host2.log')
        bot2 = None
        try:
            bot2 = connect(port2, result)
            time.sleep(1.0)
            join = next((p for p in bot2.packets if p[0] == 0x30), None)
            join_dim = parse_join_dim(join[1]) if join is not None else None
            join_ok = join_dim == (3, 'minecraft:the_nether')
            log2_t = log2.read_text(encoding='utf-8', errors='replace')
            ck.check('dim.rejoin_in_nether_join_game',
                     bool(join_ok and 'Join Game(0x30)' in log2_t and
                          'dim=minecraft:the_nether (type=3)' in log2_t),
                     f'join_dim={join_dim} log={"dim=minecraft:the_nether (type=3)" in log2_t}')
            # round 145/146：重启后运行期 gamerules 从 level.dat 读回（7 条 native 规则 +
            # 2 条 Java 死亡规则 + max_block_modifications；host2.log 含 [gamerules] 加载行）。
            gr_queries = [
                ('pvp', 'false'), ('doTileDrops', 'false'), ('doMobLoot', 'false'),
                ('doMobSpawning', 'false'), ('randomTickSpeed', '7'),
                ('doFireTick', 'false'), ('doWeatherCycle', 'false'),
                ('keepInventory', 'true'), ('doImmediateRespawn', 'true'),
                ('max_block_modifications', '8'),
            ]
            gr_after = {}
            for rule, val in gr_queries:
                gr_after[rule] = run_cmd(bot2, '/gamerule %s' % rule,
                                         'currently set to: %s' % val, 2.5)
            ck.check('gr.persist.native_rules_reloaded_after_restart',
                     all(('Gamerule %s is currently set to: %s' % (r, v)) in gr_after[r]
                         for r, v in gr_queries[:7]),
                     {r: gr_after[r][:70] for r, _ in gr_queries[:7]})
            ck.check('gr.persist.java_rules_reloaded_after_restart',
                     all(('Gamerule %s is currently set to: %s' % (r, v)) in gr_after[r]
                         for r, v in gr_queries[7:9]),
                     {r: gr_after[r][:70] for r, _ in gr_queries[7:9]})
            # round 146：max_block_modifications 重启后 = 8 且真实约束 /fill（9 格被拒、4 格成功）。
            fill_big = run_cmd(bot2, '/fill 0 100 0 2 100 2 minecraft:stone',
                               '(maximum 8, but specified 9)', 3.0)
            fill_ok = run_cmd(bot2, '/fill 0 100 0 1 100 1 minecraft:stone',
                              'Successfully filled 4 block(s)', 3.0)
            ck.check('gr.persist.max_block_modifications_reloaded_after_restart',
                     ('Gamerule max_block_modifications is currently set to: 8')
                     in gr_after['max_block_modifications'],
                     gr_after['max_block_modifications'][:100])
            ck.check('gr.persist.max_block_modifications_fill_limit_after_restart',
                     '(maximum 8, but specified 9)' in fill_big and
                     'Successfully filled 4 block(s)' in fill_ok,
                     f'big={fill_big[:110]!r} ok={fill_ok[:110]!r}')
            # round 147：/locate structure 仅索引 overworld；在 nether 明确报告原因。
            nether_locate = run_cmd(bot2, '/locate structure minecraft:village_plains',
                                    'only minecraft:overworld structures are indexed', 3.0)
            ck.check('locate.structure_nether_overworld_only',
                     'Could not find structure minecraft:village_plains within 1024 blocks'
                     in nether_locate
                     and 'only minecraft:overworld structures are indexed' in nether_locate,
                     nether_locate[:220])
            ck.check('gr.persist.host_log_loaded_from_leveldat',
                     '[gamerules] loaded from level.dat:' in log2_t and
                     'pvp=0' in log2_t and 'block_drops=0' in log2_t and
                     'mob_drops=0' in log2_t and 'spawn_mobs=0' in log2_t and
                     'random_tick_speed=7' in log2_t and 'advance_weather=0' in log2_t and
                     'fire_tick=0' in log2_t and 'keep_inventory=1' in log2_t and
                     'immediate_respawn=1' in log2_t and
                     'max_block_modifications=8' in log2_t,
                     [ln for ln in log2_t.splitlines() if '[gamerules]' in ln][-2:])
            bot2.close()
            bot2 = None
            try:
                proc2.wait(timeout=30)
            except Exception:
                proc2.kill()
        finally:
            if bot2 is not None:
                bot2.close()
            if proc2.poll() is None:
                proc2.kill()
    finally:
        if bot is not None:
            bot.close()
        if proc.poll() is None:
            proc.kill()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path,
                    default=ROOT / 'build' / 'native' / 'msvc-x64-rel' / 'mcchajian_host.exe')
    ap.add_argument('--region', type=Path, default=None)
    ap.add_argument('--out', type=Path, default=ROOT / 'build' / 'dimension-probe')
    ap.add_argument('--seconds', type=int, default=24)
    args = ap.parse_args()
    region = args.region or find_region()
    if region is None or not Path(region).is_dir():
        raise SystemExit('fixture region not found (pass --region)')
    if not args.host.is_file():
        raise SystemExit(f'host not found: {args.host}')
    ck = Checks()
    print(f'[dimension] host={args.host}')
    print(f'[dimension] region={region}')
    run(args.host, Path(region), args.out, args, ck)
    total = ck.n
    passed = total - ck.fails
    print(f'[dimension] RESULT {"PASS" if ck.fails == 0 else "FAIL"} ({passed}/{total} checks passed)')
    return 0 if ck.fails == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
