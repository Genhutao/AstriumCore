"""Fortress CreatureSpawner snapshots, event vetoes, countdown and restart persistence."""
from __future__ import annotations

import json
from pathlib import Path
import time

import functional_probe as fp
from dimension_probe import parse_sync_pos
from dragon_battle_probe import check, chunk_at
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'SpawnWitness'
COORD = (48, 67, 29)
XYZ = ' '.join(map(str, COORD))
SETTINGS = dict(marker='fortress', min=100, max=140, count=1, limit=5, range=4, required=13)


def paper(admin, operation='read', **expected):
    reply = command(admin, '/spawnprobe ' + operation, 'SP ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('SP ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        check(row.get(key) == str(value), 'spawner event', operation, key, value, row)
    return row


def goto(admin, point, chunk=False, restart=False):
    mark = len(admin.packets)
    command(admin, f"/execute in the_nether run tp {ADMIN} " + ' '.join(map(str, point)), 'Teleported')
    check(admin.wait_packet(lambda p: p[0] == 0x46 and parse_sync_pos(p[1])[1:] == point, 20, mark),
          'teleport', point, admin.error)
    admin.move(*point)
    if chunk:
        # Restart restores the same Nether view. The target can already be
        # present in the initial login chunks, so a local /tp need not resend it.
        chunk_at(admin, 0 if restart else mark, COORD[0], COORD[2])
    command(admin, f'/execute in the_nether if block {XYZ} spawner', 'Test passed')


def run(args):
    out = stage(args, 'fortress-spawner', ADMIN)
    compile_plugin(out, Path(__file__).with_name('spawner-plugin'), 'SpawnerProbe')
    result = {}
    for run in ('active', 'restart'):
        with server(out, args, run, ADMIN) as (admin, join):
            fp.wait_initial_sync(admin)
            command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
            # No natural spawns. A non-spectator in the same world still activates the cage.
            if run == 'active':
                command(admin, '/gamemode creative', 'Creative')
            goto(admin, (48.5, 67., 35.5), chunk=True, restart=run == 'restart')
            if run == 'restart':
                row = paper(admin, 'read ' + XYZ, active='true', **SETTINGS)
                check(int(row['delay']) > 9500, 'stored countdown', row)
                deadline = time.monotonic() + 5
                while row['alive'] == '0' and time.monotonic() < deadline:
                    time.sleep(.16)
                    row = paper(admin, **SETTINGS)
                check(row['alive'] == '1', 'saved spawn reason', row)
                result[run] = row
                continue
            result['settings'] = paper(admin, 'setup ' + XYZ, active='true', **SETTINGS)
            for mode, order in [('sourcecancel', 'S'), ('creaturecancel', 'SC'), ('allow', 'SC')]:
                paper(admin, mode, mode=mode, order='-', **SETTINGS)
                deadline = time.monotonic() + 14
                while True:
                    time.sleep(.18)
                    row = paper(admin, **SETTINGS)
                    if row['order'] == order or time.monotonic() > deadline:
                        break
                row = paper(admin, order=order, active='true', source=1, creature=int('C' in order),
                            valid=str(mode == 'allow').lower(), accepted=int(mode == 'allow'),
                            denied=int(mode != 'allow'), **SETTINGS)
                check(int(row['wire']) > 0 and 0 < int(row['delay']) < 140, 'delayed spawn', row)
                result[mode] = row
                print('PASS', mode, row, flush=True)
            paper(admin, 'ignore', **SETTINGS)
            goto(admin, (48.5, 67., 48.5))
            initial = paper(admin, active='false', **SETTINGS)
            time.sleep(.66)
            result['paused'] = paper(admin, delay=initial['delay'], active='false', **SETTINGS)
            command(admin, '/save-all flush', 'Saved')
    path = out / 'result.json'
    path.write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', path, flush=True)
    return result


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
