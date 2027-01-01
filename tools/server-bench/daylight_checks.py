"""Compare Bukkit daylight, raw sky and snapshots with the complete default 774 day cycle."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import time

import functional_probe as fp
from dragon_battle_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'DaylightReader'


def query(admin, args=''):
    raw = command(admin, ('/dayprobe ' + args).strip(), 'DL ', timeout=15).decode('utf8', 'replace')
    return dict(pair.split('=', 1) for pair in raw.split('DL ', 1)[1].rsplit(' end', 1)[0].split())


def at(admin, tick):
    command(admin, '/time set ' + str(tick), 'Set the time to ' + str(tick))
    row = query(admin, 'dimensions')
    check(int(row['at']) == tick, 'unexpected time', tick, row)
    return row


def levels(bot):
    values = [0., 0.]
    for pid, payload, _ in bot.packets:
        if pid == 0x26 and len(payload) == 5 and payload[0] in (7, 8):
            values[payload[0] - 7] = struct.unpack_from('>f', payload, 1)[0]
    return values


def daylight(rain, thunder):
    # The network transports independent raw strengths. Sky brightness uses
    # effective thunder (rain * raw thunder), and applies rain only to the rest.
    storm = rain * thunder
    light = 15. - (rain - storm) * .3125 * 11.
    light += (4. - light) * .52734375 * storm
    return 15 - int(15 - light)


def settled(admin, weather, noon):
    command(admin, '/weather ' + weather + ' 600s', 'Set the weather to')
    target = [int(weather != 'clear'), int(weather == 'thunder')]
    deadline = time.monotonic() + 20
    samples = []
    while True:
        before = levels(admin)
        row = query(admin)
        after = levels(admin)
        observed = int(row['over'].split('/')[2])
        # A main-thread command can be separated from the last network publication by a tick.
        possible = {daylight(max(0., min(1., rain + dr)), max(0., min(1., thunder + dt)))
                    for rain, thunder in (before, after)
                    for dr in (-.0101, 0, .0101) for dt in (-.0101, 0, .0101)}
        check(observed in possible and row['over'] == f'15/0/{observed}/' + str(observed > 11).lower(),
              'wrong weather fade', before, row, after, possible)
        samples.append([*after, observed])
        if (before == after == target and row['rain'] == str(weather != 'clear').lower() and
                row['thunder'] == str(weather == 'thunder').lower() and observed == noon):
            return samples
        check(time.monotonic() < deadline, 'weather did not settle', weather, row, after)
        time.sleep(.22)


def run(args):
    out = stage(args, 'daylight', ADMIN)
    compile_plugin(out, Path(__file__).with_name('daylight-plugin'), 'DaylightProbe')
    rows = {}
    with server(out, args, 'daylight', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, _):
        fp.wait_initial_sync(admin)
        command(admin, '/gamerule advance_time false', 'set to: false')
        command(admin, '/gamerule advance_weather false', 'set to: false')
        query(admin)  # Mount the currently cold secondary chunks via the public World API.
        for dim in ('overworld', 'the_nether', 'the_end'):
            command(admin, f'/execute in minecraft:{dim} run setblock 8 232 6 stone', 'Changed the block')
        for weather, noon, scale, daylight in [('clear', 15, 256, 13045),
                                                ('rain', 12, 176, 12003),
                                                ('thunder', 10, 121, 0)]:
            command(admin, '/time set 6000', 'Set the time to 6000')
            fade = settled(admin, weather, noon)
            if weather != 'clear':
                channel = 1 if weather == 'thunder' else 0
                check(any(0 < sample[channel] < 1 for sample in fade),
                      'missing intermediate weather values', weather, fade)
            midday = query(admin, 'dimensions')
            check(midday['nether'] == '0/0/0/false' and midday['ender'] == '15/0/15/false',
                  'bad fixed-time dimension', weather, midday)
            total = 0
            for start in range(0, 24000, 4000):
                row = query(admin, f'{start} {start + 4000}')
                check(int(row['ticks']) == 4000 and int(row['scale']) == scale, weather, row)
                total += int(row['day'])
            check(total == daylight, 'day length', weather, total, daylight)
            night = at(admin, 18000)
            check(night['over'] == '15/0/4/false' and night['nether'] == midday['nether'] and
                  night['ender'] == midday['ender'], 'wrong midnight sky', weather, night)
            rows[weather] = dict(samples=24000, daytime=total, noon=midday, midnight=night, fade=fade)
            print(f'PASS {weather} 24000 ticks, {total} daytime, fixed-time worlds and snapshots', flush=True)
        command(admin, '/time set 6000', 'Set the time to 6000')
        rows['clearing'] = settled(admin, 'clear', 15)
        check(any(0 < rain < 1 and 0 < storm < 1 for rain, storm, _ in rows['clearing']),
              'missing mixed transition', rows['clearing'])
        rows['sunset'] = [at(admin, t) for t in (12522, 12523, 23477, 23478)]
        check([r['over'] for r in rows['sunset']] ==
              ['15/0/12/true', '15/0/11/false', '15/0/11/false', '15/0/12/true'],
              'incorrect clear sunrise or sunset', rows['sunset'])
    (out / 'result.json').write_text(json.dumps(rows, indent=2) + chr(10), encoding='utf8')
    print('PASS 72000 weather/daylight samples', out / 'result.json', flush=True)
    return rows


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
