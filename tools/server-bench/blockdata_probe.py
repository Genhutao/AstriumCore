#!/usr/bin/env python3
"""Compare protocol 774 block data, typed reads, writes, transforms and flags with independent fixture checksums."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import struct
import zlib

from command_probe import Probe, pids_since, wait_until
from isolated_command_probe import boot, compile_plugin, prepare_world


def trial(p, args, expect, bot):
    base = Path(__file__).with_name('blockdata-probe')
    checks = json.loads((base / 'expected.json').read_text(encoding='utf8'))
    code = expect('blockapi.mutations', '/blockapi check', 'BLOCKAPI ')
    p.check('mutations', 'BLOCKAPI ok' in code, code)
    for dim, name, face in [('overworld', 'world', 'EAST'), ('the_nether', 'world_nether', 'SOUTH'),
                             ('the_end', 'world_the_end', 'WEST')]:
        start = len(bot.packets)
        expect('travel.' + name, '/execute in ' + dim + ' run tp @s 18.5 221 20.5', 'Teleported')
        wanted = {0x46} if dim == 'overworld' else {0x46, 0x50, 0x2c}
        p.check('travel.sync.' + name, wait_until(lambda: wanted.issubset(pids_since(bot, start)), 8.0))
        expect('source.' + name, '/execute if dimension ' + dim, 'Test passed')
        result = expect('write.' + name, f'/blockapi world {name} {face}', 'BLOCKAPI ')
        p.check('world.state.' + name, f'world={name} facing={face}' in result, result)
        for flag in (True, False):
            bot.send(0x1d, struct.pack('>dddB', 18.5, 221.0 if flag else 221.25, 20.5, int(flag)))
            label = name + '.' + str(flag).lower()
            result = expect('mine.' + label, '/blockapi mining ' + str(flag).lower(), 'BLOCKAPI ', 5.0)
            p.check('mining.' + label, 'mining=' + str(flag).lower() in result, result)
        bot.send(0x1d, struct.pack('>dddB', 18.5, 221.32, 20.5, 0))
        result = expect('water.' + name, '/blockapi surface', 'BLOCKAPI ', 5.0)
        p.check('surface.' + name, 'surface=ok' in result, result)
    for dim, face in [('overworld', 'east'), ('the_nether', 'south'), ('the_end', 'west')]:
        expect('verify.' + dim, '/execute in ' + dim + ' if block 19 234 18 '
               + 'minecraft:oak_stairs[facing=' + face + ',waterlogged=true]', 'Test passed', 4.0)
    support = json.loads((base / 'support-expected.json').read_text(encoding='utf8'))
    total = checks['states']
    p.check('support.scenarios', support['states'] == total and support['scenarios'] == 256
            and support['window'] == checks['window'])
    window = checks['window']
    for index, expected in enumerate(checks['crc32']):
        start = index * window
        count = min(window, total - start)
        line = expect(f'window.{start}', f'/blockapi scan {start} {count}', 'BLOCKAPI ', 12.0)
        match = re.search(r'BLOCKAPI next=(\d+) crc=([0-9a-f]+) behavior=([0-9a-f]+) support=([0-9a-f]+)', line)
        if not match or int(match[1]) != start + count:
            raise RuntimeError(f'Cannot continue at {start}: {line}')
        p.check(f'palette.{start}', match[2].zfill(8) == expected, f'{match[2]} vs {expected}')
        behavior = checks['behavior_crc32'][index]
        p.check(f'behavior.{start}', match[3].zfill(8) == behavior, f'{match[3]} vs {behavior}')
        expected_support = support['crc32'][index]
        p.check(f'support.{start}', match[4].zfill(8) == expected_support, f'{match[4]} vs {expected_support}')
    observed = (p.out / 'block-api-observed.tsv').read_bytes().splitlines(keepends=True)
    p.check('palette.count', len(observed) == total, len(observed))
    p.check('palette.blocks', len({row.split(b'\t')[1] for row in observed}) == checks['blocks'])
    p.check('palette.types', len({row.split(b'\t')[2] for row in observed}) == checks['data_types'])
    actual = [f'{zlib.crc32(b"".join(observed[i:i + window])):08x}' for i in range(0, len(observed), window)]
    p.check('palette.file', actual == checks['crc32'])
    if args.reference:
        wanted = args.reference.read_bytes().splitlines(keepends=True)
        mismatch = [i for i, (a, b) in enumerate(zip(observed, wanted)) if a != b]
        p.check('palette.exact', observed == wanted, {'mismatches': len(mismatch), 'sample': mismatch[:8]})
    rows = (p.out / 'block-behavior-observed.tsv').read_bytes().splitlines(keepends=True)
    p.check('behavior.count', len(rows) == total, len(rows))
    actual = [f'{zlib.crc32(b"".join(rows[i:i + window])):08x}' for i in range(0, len(rows), window)]
    p.check('behavior.file', actual == checks['behavior_crc32'])
    profiles = {tuple(row.rstrip(b'\n').split(b'\t')[15:22]) for row in rows}
    p.check('behavior.profiles', len(profiles) == checks['sound_groups'], len(profiles))
    masks = {int(row.split(b'\t')[22]) for row in rows}
    p.check('behavior.support', len(masks) == checks['support_profiles'], len(masks))
    tools = sum(len(row.split(b'\t')[23].split()) for row in rows)
    p.check('behavior.tools', tools == checks['tool_checks'], tools)
    setters = sum(len(row.split(b'\t')[12].split()) for row in rows)
    p.check('behavior.setters', setters == checks['setter_checks'], setters)
    cases = (p.out / 'block-support-observed.tsv').read_bytes().splitlines(keepends=True)
    p.check('support.count', len(cases) == total, len(cases))
    actual = [f'{zlib.crc32(b"".join(cases[i:i + window])):08x}' for i in range(0, len(cases), window)]
    p.check('support.file', actual == support['crc32'])
    if args.support_reference:
        wanted = args.support_reference.read_bytes().splitlines(keepends=True)
        mismatch = [i for i, (a, b) in enumerate(zip(cases, wanted)) if a != b]
        p.check('support.exact', cases == wanted, {'mismatches': len(mismatch), 'sample': mismatch[:8]})
    if args.behavior_reference:
        wanted = args.behavior_reference.read_bytes().splitlines(keepends=True)
        mismatch = [i for i, (a, b) in enumerate(zip(rows, wanted)) if a != b]
        p.check('behavior.exact', rows == wanted, {'mismatches': len(mismatch), 'sample': mismatch[:8]})


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--world-dir', type=Path, required=True)
    parser.add_argument('--classes', default=os.pathsep.join(
        str(root / 'java' / part / 'build' / 'classes') for part in ('rt', 'demo')))
    parser.add_argument('--reference', type=Path, help='Optional TSV from BlockDataApiFixture for exact comparison')
    parser.add_argument('--behavior-reference', type=Path, help='Optional behavior TSV for exact comparison')
    parser.add_argument('--support-reference', type=Path, help='Optional support TSV for exact comparison')
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if out.exists() and any(out.iterdir()):
        parser.error('Provide an empty --out directory')
    out.mkdir(exist_ok=True, parents=True)
    args.plugins = compile_plugin(out, args.classes, root, 'blockdata-probe', 'BlockDataProbe',
                                  extra_sources=('BlockDataChecks.java', 'BlockSupportChecks.java'))
    p = Probe(out, 0)
    try:
        world = prepare_world(out, args.world_dir.resolve())
        boot(p, args, world, 'data', lambda expect, bot: trial(p, args, expect, bot), with_bot=True)
    except Exception as exc:
        import traceback
        traceback.print_exc()
        p.check('completed', False, repr(exc))
    p.result.update({'checks_count': len(p.result['checks']), 'failed': p.failed, 'pass': not p.failed})
    (out / 'result.json').write_text(json.dumps(p.result, ensure_ascii=False, indent=2), encoding='utf8')
    print(json.dumps({'pass': not p.failed, 'checks': len(p.result['checks']), 'failed': p.failed}))
    return int(bool(p.failed))


if __name__ == '__main__':
    raise SystemExit(main())
