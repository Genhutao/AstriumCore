"""Live Paper ray, targeting, hit box, and material iterator checks in three worlds."""
from __future__ import annotations

import json
from pathlib import Path
import re

import functional_probe as fp
from chunk_api_probe import WORLDS
from worldgen_probe import patch_leveldat
from paper_probe_host import arguments, command, compile_plugin, server, stage

ADMIN = 'RayReader'


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'ray', ADMIN)
    patch_leveldat(out / 'world', noise=True)
    compile_plugin(out, Path(__file__).parent / 'ray-plugin', 'RayProbe')
    counts = {}
    with server(out, args, 'trace', ADMIN) as (bot, join):
        fp.wait_initial_sync(bot)
        other = join('RayTarget')
        fp.wait_initial_sync(other)
        for mode in [*WORLDS, 'players']:
            before = len(bot.packets)
            other_before = len(other.packets)
            reply = command(bot, '/rayprobe ' + mode, 'RAY ' + mode + ' ok', timeout=40)
            match = re.search(rb' ok (\d+)', reply)
            if not match:
                raise AssertionError(('missing count', mode, reply))
            if mode == 'players':
                if not bot.wait_packet(lambda p: p[0] == 0x77 and fp.body_has(p[1], 'RAY later ok'),
                                       start=before, timeout=10):
                    raise AssertionError('delayed reply lost')
                for message in ('RAY later ok', 'RAY players ok'):
                    for client, offset, expected in ((bot, before, 1), (other, other_before, 0)):
                        actual = sum(p[0] == 0x77 and fp.body_has(p[1], message) for p in client.packets[offset:])
                        if actual != expected:
                            raise AssertionError((client.name, message, actual, expected))
            counts[mode] = int(match[1])
            print('PASS', mode, counts[mode], flush=True)
    result = {'pass': True, 'checks': sum(counts.values()), 'cases': counts}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result, out / 'result.json')


if __name__ == '__main__':
    main()
