#!/usr/bin/env python3
"""Check protocol 774 dimension data on joins, travel, death and cold reconnect.

All commands, generator changes and player saves are confined to staged copies.
"""
from contextlib import contextmanager
import gzip
import hashlib
import json
import sys
import zlib

import functional_probe as fp
from end_crystal_probe import network_tag
from paper_probe_host import ROOT, arguments, command, server, stage
from worldgen_probe import leveldat_raw, patch_leveldat

sys.path.insert(0, str(ROOT / 'tools' / 'minecraft-versions'))
from release_chunks import boolean, bounded, require
from viaproxy import Payload

ADMIN, PLAYER = 'MapControl', 'MapScout'
OVERWORLD, CAVES, END, NETHER = ('minecraft:' + name for name in
                                  ('overworld', 'overworld_caves', 'the_end', 'the_nether'))
TYPES = {OVERWORLD: (-64, 384, 384, 1), CAVES: (-64, 384, 384, 1),
         END: (0, 256, 256, 1), NETHER: (0, 256, 128, 0)}
CORE = b'\1' + b''.join(map(fp.mcstr, ('minecraft', 'core', '1.21.11')))


class Peer(fp.Bot):
    def __init__(self, port, known):
        super().__init__(port, 1, PLAYER, [])
        self.known = known
        self.offer = False
        self.dimensions = None

    def send(self, pid, body=b''):
        if self.state == 'config' and pid == 7:
            require(self.offer and body == b'\0', 'unexpected core acknowledgement')
            body = CORE if self.known else body
        super().send(pid, body)

    def handle_frame(self, raw):
        if self.state == 'config':
            payload = raw
            if self.threshold is not None:
                size, offset = fp.read_vi(raw)
                payload = zlib.decompress(raw[offset:]) if size else raw[offset:]
                require(not size or size == len(payload), 'invalid compressed config')
            data = Payload(payload)
            kind = data.varint()
            if kind == 0x0e:
                require(not self.offer and data.data[data.offset:] == CORE, 'unexpected pack offer')
                self.offer = True
            elif kind == 7 and data.string() == 'minecraft:dimension_type':
                require(self.dimensions is None and data.varint() == len(TYPES), 'dimension count')
                for name, bounds in TYPES.items():
                    require(data.string() == name and boolean(data) != self.known, 'dimension type or mode')
                    if not self.known:
                        fields, data.offset = network_tag(payload, data.offset)
                        got = tuple(fields[k] for k in ('min_y', 'height', 'logical_height', 'has_skylight'))
                        require(got == bounds, f'wrong bounds for {name}: {got}')
                data.finish()
                self.dimensions = hashlib.sha256(payload).hexdigest()
        super().handle_frame(raw)


def read_spawn(body, join, name, flat, *, death=False):
    data = Payload(body)
    if join:
        require(data.unpack('>i')[0] > 0 and not boolean(data), 'entity or hardcore flag')
        require(data.varint() == 3 and {data.string() for _ in range(3)} == {OVERWORLD, NETHER, END},
                'incorrect dimensions')
        for _ in range(3):
            require(0 < data.varint() <= 256, 'invalid player or distance limit')
        for _ in range(3):
            boolean(data)
    require(data.varint() == list(TYPES).index(name) and data.string() == name, 'dimension name/type mismatch')
    seed, mode, prior = data.unpack('>qBB')
    require(mode == 0 and prior == 255 and not boolean(data), 'survival/debug flags')
    actual_flat = boolean(data)
    if boolean(data):
        require(data.string() in (OVERWORLD, END, NETHER), 'unknown last death dimension')
        data.read(8)
    bounded(data, 0x7fffffff, 'portal cooldown')
    sea = (data.varint() ^ 0x80000000) - 0x80000000
    if join:
        require(not boolean(data), 'unexpected secure chat')
    else:
        require(data.unpack('>B')[0] == (0 if death else 3), 'wrong transfer flags')
    data.finish()
    expected = {OVERWORLD: (flat, -63 if flat else 63), END: (False, 0), NETHER: (False, 32)}[name]
    require((actual_flat, sea) == expected, f'{name} flat/sea {(actual_flat, sea)} != {expected}')
    return dict(packet='join' if join else 'death' if death else 'travel', dimension=name,
                flat=actual_flat, sea=sea, seed=seed, wire=body.hex())


def receive(bot, pid, start):
    reply = bot.wait_packet(lambda p: p[0] == pid, 25, start)
    require(reply and not bot.error and not bot.kicked, f'packet {pid:#x} unavailable: {bot.error}')
    return reply[1]


def transition(admin, bot, records, flat, name, *, death=False):
    start = len(bot.packets)
    if death:
        command(admin, '/kill ' + PLAYER, 'Killed')
        receive(bot, 0x42, start)
        bot.send(0x0b, b'\0')
    else:
        command(admin, f'/execute in {name} run tp {PLAYER} 8.5 95 8.5', 'Teleported')
    row = read_spawn(receive(bot, 0x50, start), False, name, flat, death=death)
    receive(bot, 0x46, start)
    records.append(row)


@contextmanager
def connect(out, args, records, phase, initial, *, flat, known=False, disabled=False):
    options = dict(MCCHAJIAN_MOBS_DISABLE='1')
    if disabled:
        options['MCCHAJIAN_WORLDGEN'] = '0'
    with server(out, args, phase, ADMIN, properties={'gamemode': 'survival', 'online-mode': 'false'},
                **options) as (admin, _):
        bot = Peer(admin.port, known)
        bot.start()
        try:
            require(bot.ready.wait(30) and not bot.error, f'login failed: {bot.error}')
            fp.wait_initial_sync(bot)
            require(bot.offer and bot.dimensions, 'missing dimension registry')
            row = read_spawn(receive(bot, 0x30, 0), True, initial, flat)
            row.update(core=known, registry=bot.dimensions)
            records.append(row)
            yield admin, bot
            require(not bot.error and not bot.kicked, f'unexpected disconnect: {bot.error}')
        finally:
            bot.close()


def trial(args, case):
    out = stage(args, 'spawn-' + case, ADMIN)
    world = out / 'world'
    flat = case in ('flat', 'features')
    if not flat:
        patch_leveldat(world, noise=True)
    elif case == 'features':
        flag = b'\x01\0\x08features\0'
        raw = leveldat_raw(world)
        require(raw.count(flag) == 1, 'expected vanilla flat preset')
        (world / 'level.dat').write_bytes(gzip.compress(raw.replace(flag, flag[:-1] + b'\1')))
    records = []
    if case in ('flat', 'noise'):
        with connect(out, args, records, 'first', OVERWORLD, flat=flat) as (admin, bot):
            transition(admin, bot, records, flat, OVERWORLD, death=True)
            transition(admin, bot, records, flat, NETHER)
        with connect(out, args, records, 'nether', NETHER, flat=flat, known=True) as (admin, bot):
            transition(admin, bot, records, flat, END)
        with connect(out, args, records, 'end', END, flat=flat) as (admin, bot):
            transition(admin, bot, records, flat, OVERWORLD, death=True)
    else:
        with connect(out, args, records, 'disabled', OVERWORLD, flat=flat, disabled=True):
            pass
    require(len({row['seed'] for row in records}) == 1, 'changed biome seed')
    (out / 'report.json').write_text(json.dumps(dict(case=case, records=records), indent=2) + '\n', 'utf8')
    print('PASS', case, [(r['packet'], r['dimension'], r['flat'], r['sea']) for r in records], flush=True)


if __name__ == '__main__':
    parser = arguments(__doc__)
    cases = ('flat', 'noise', 'features', 'disabled')
    parser.add_argument('--cases', nargs='+', choices=cases, default=cases)
    opts = parser.parse_args()
    for scenario in opts.cases:
        trial(opts, scenario)
