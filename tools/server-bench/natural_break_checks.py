"""Exercise Paper Block and BlockState drop APIs on an isolated live server."""
from __future__ import annotations

import json
from pathlib import Path
import re

import functional_probe as fp
from nether_portal_checks import check, tp
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'NaturalWitness'
POINT = (15, -59, 5)
XYZ = ' '.join(map(str, POINT))


def run(args):
    out = stage(args, 'natural-break', ADMIN)
    compile_plugin(out, Path(__file__).with_name('natural-break-plugin'), 'NaturalBreakProbe')
    report = {}
    with server(out, args, 'break', ADMIN, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        command(admin, '/gamerule doMobSpawning false', 'is now set to: false')
        tp(admin, admin, (15.5, -59., 15.5), ADMIN)
        command(admin, f'/setblock {XYZ} stone', 'Changed the block')
        raw = command(admin, '/breakprobe inspect', 'NB inspect ok').decode('utf8', 'replace')
        count = int(re.search(r'checks=(\d+) state=DIAMOND_ORE', raw)[1])
        check(count > 160, 'inspect assertions', count)
        command(admin, f'/execute if block {XYZ} diamond_ore', 'Test passed')
        report['inspect'] = count
        print('PASS', count, 'tool, entity, state and neighbor assertions', flush=True)
    path = out / 'result.json'
    path.write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print('PASS', len(report), 'natural break cases', path, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
