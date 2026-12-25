#!/usr/bin/env python3
"""Protocol probe: managed container placement robustness (round 109 / 第 147 轮).

验证 host 侧托管放置（hopper/chest/barrel 等容器方块）在进服边界与瞬态失败下不再静默回滚：

  1. early_normal：bot 在 Sync Position 后**立即**（不等 join-settle）发 HOPPER 放置 →
     hopper 真实落地（Block Update 0x08/0x52 at (0,-59,0)，state=11111）且可开窗 (type 16)；
     日志无 `managed placement FAILED` / `deferred`。
  2. ready_deferral：host env `MCCHAJIAN_TEST_MANAGED_READY_FALSE=3`（前 3 次就绪判定强制
     false，模拟玩家/背包未就绪）→ 放置延迟重试后落地并可开窗；日志含
     `managed placement deferred: player/inventory not ready (wait=1/40)`，无 FAILED。
  3. commit_retry：host env `MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE=1`（首次 commit 强制
     失败）→ 事件仅派发一次、commit 延迟重试一次后落地并可开窗；日志含
     `managed placement Java commit returned false` + `managed placement commit deferred
     (retry once)`，无 FAILED。

真实 host + 协议 774 bot + 真实 store；host env 测试钩子仅在显式设置时生效（正常 host 无影响）。
用法：
  python -B -X utf8 tools/server-bench/managed_early_probe.py \
      --host build/native/msvc-x64-rel/mcchajian_host.exe --out build/managed-early
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import functional_probe as fp  # noqa: E402
import container_round2_probe as cp  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_HOST = ROOT / 'build/native/msvc-x64-rel/mcchajian_host.exe'
DEFAULT_FIXTURE = Path('J:/MC-chajian/fixtures/world-20261209')
PLAYER = 'ProbeA'
HOPPER_STATE = 11111
POS = (0, -59, 0)  # hopper placed on top of ground block (0,-60,0)


def prepare(case_out: Path, fixture: Path):
    if case_out.exists():
        shutil.rmtree(case_out)
    world = case_out / 'world'
    (world / 'region').parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(fixture / 'region', world / 'region')
    for name in ('level.dat', 'data'):
        src = fixture / name
        if src.is_dir():
            shutil.copytree(src, world / name)
        elif src.exists():
            (world / name).write_bytes(src.read_bytes())
    ops = case_out / 'ops.json'
    ops.write_text(json.dumps([{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(PLAYER))),
                                'name': PLAYER, 'level': 4,
                                'bypassesPlayerLimit': False}]), encoding='utf8')
    deps = case_out / 'tools/codegen'
    deps.mkdir(parents=True, exist_ok=True)
    (deps / 'deps-cp.txt').write_bytes((ROOT / 'tools/codegen/deps-cp.txt').read_bytes())
    return world, ops


def start_host(host: Path, case_out: Path, world: Path, ops: Path, port: int,
               seconds: int, env_extra: dict[str, str]):
    classes = f'{ROOT}/java/rt/build/classes;{ROOT}/java/demo/build/classes'
    env = {k: v for k, v in os.environ.items()
           if not k.startswith('MCCHAJIAN_') and not k.startswith('ASTRIUM_')}
    env['ASTRIUM_LITE'] = '0'
    env['MCCHAJIAN_OPS_JSON'] = str(ops)
    env.update(env_extra)
    cmd = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port),
           '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
           '--store-area', '4', '--hold-seconds', str(seconds),
           '--classes', classes, '--max-players', '4']
    log_path = case_out / 'host.log'
    logf = log_path.open('wb')
    try:
        proc = subprocess.Popen(cmd, cwd=case_out, env=env, stdout=logf,
                                stderr=subprocess.STDOUT)
    finally:
        logf.close()
    return proc, log_path


def run_case(name: str, host: Path, fixture: Path, out: Path, env_extra: dict[str, str],
             wait_join: bool, checks: dict, result: dict):
    case_out = out / name
    world, ops = prepare(case_out, fixture)
    port = fp.free_port()
    proc, log_path = start_host(host, case_out, world, ops, port, 8, env_extra)
    bot = None
    info = {'case': name, 'env': env_extra, 'wait_join': wait_join}
    try:
        bot = cp.connect(port, {'checks': {}})
        if wait_join:
            cp.wait_join_settled(bot)
        bot.creative_slot(36, 1, cp.item_id('HOPPER'))
        if wait_join:
            time.sleep(0.3)
        st = len(bot.packets)
        bot.use_item_on(POS[0], POS[1] - 1, POS[2], 1, 1)
        update = None
        end = time.time() + 6.0
        while time.time() < end:
            for u in cp.iter_block_updates(bot.packets, st):
                if u[:3] == POS and u[3] != 0:
                    update = u
                    break
            if update is not None:
                break
            time.sleep(0.05)
        info['update'] = update
        wh = {}
        if update is not None:
            wh = cp.open_window(bot, POS[0], POS[1], POS[2], 2)
            if wh.get('type') != 16:
                time.sleep(0.3)
                wh = cp.open_window(bot, POS[0], POS[1], POS[2], 3)
        info['window'] = {'type': wh.get('type'), 'title': (wh.get('title') or '')[:80],
                          'count': wh.get('count')}
        time.sleep(0.3)
    except Exception as exc:  # noqa: BLE001
        info['error'] = repr(exc)
    finally:
        try:
            if bot is not None:
                bot.close()
        except Exception:
            pass
        try:
            proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            proc.kill()
    info['host_exit'] = proc.returncode
    try:
        log = log_path.read_text(encoding='utf8', errors='replace')
    except OSError:
        log = ''
    info['log_flags'] = {
        'deferred_ready': 'managed placement deferred: player/inventory not ready' in log,
        'deferred_commit': 'managed placement commit deferred (retry once)' in log,
        'commit_false': 'managed placement Java commit returned false' in log,
        'failed': 'managed placement FAILED' in log,
        'defer_count': log.count('managed placement deferred: player/inventory not ready'),
    }
    update = info.get('update')
    placed = bool(update is not None and update[3] == HOPPER_STATE)
    gui = info.get('window', {}).get('type') == 16
    failed_clean = not info['log_flags']['failed']
    result[name] = info
    return placed, gui, info['log_flags'], failed_clean, info.get('host_exit') == 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', type=Path, default=DEFAULT_HOST)
    ap.add_argument('--fixture', type=Path, default=DEFAULT_FIXTURE)
    ap.add_argument('--out', type=Path, default=ROOT / 'build/managed-early')
    args = ap.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    checks = {}
    result = {'checks': checks, 'cases': {}}

    def ck(name, ok, detail=None):
        checks[name] = bool(ok)
        print(('PASS ' if ok else 'FAIL ') + name + ('' if detail is None else
              ' :: ' + str(detail)[:260]), flush=True)

    host = args.host.resolve()
    fixture = args.fixture.resolve()
    placed, gui, flags, clean, rc = run_case('early_normal', host, fixture, out, {}, False,
                                             checks, result['cases'])
    ck('early_normal.hopper_placed', placed, flag_detail(flags))
    ck('early_normal.gui_opened', gui, result['cases']['early_normal'].get('window'))
    ck('early_normal.log_clean', clean and rc and not flags['deferred_ready']
       and not flags['deferred_commit'], flags)

    placed, gui, flags, clean, rc = run_case('ready_deferral', host, fixture, out,
                                             {'MCCHAJIAN_TEST_MANAGED_READY_FALSE': '3'}, True,
                                             checks, result['cases'])
    ck('ready_deferral.hopper_placed_after_wait', placed, flag_detail(flags))
    ck('ready_deferral.gui_opened', gui, result['cases']['ready_deferral'].get('window'))
    ck('ready_deferral.log_deferred_no_failed',
       clean and rc and flags['deferred_ready'] and not flags['failed'], flags)

    placed, gui, flags, clean, rc = run_case('commit_retry', host, fixture, out,
                                             {'MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE': '1'},
                                             True, checks, result['cases'])
    ck('commit_retry.hopper_placed_after_retry', placed, flag_detail(flags))
    ck('commit_retry.gui_opened', gui, result['cases']['commit_retry'].get('window'))
    ck('commit_retry.log_retry_no_failed',
       clean and rc and flags['commit_false'] and flags['deferred_commit']
       and not flags['failed'], flags)

    failed = [k for k, v in checks.items() if not v]
    result['failed'] = failed
    result['pass'] = not failed
    (out / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                     encoding='utf8')
    print('RESULT:', 'PASS' if not failed else 'FAIL', '(%d checks, %d failed)' %
          (len(checks), len(failed)), flush=True)
    return 0 if not failed else 1


def flag_detail(flags):
    return {k: flags[k] for k in ('deferred_ready', 'deferred_commit', 'commit_false',
                                  'failed', 'defer_count')}


if __name__ == '__main__':
    sys.exit(main())
