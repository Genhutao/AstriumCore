"""Real 774 sky and block light in the two 0..255 worlds, including borders and reload."""
from __future__ import annotations

import json
import struct
import time
import uuid

import functional_probe as fp
from managed_dimension_probe import check, travel
from paper_probe_host import arguments, command, server, stage
from worldgen_probe import nibble_get, parse_chunk_payload

ADMIN, NEAR, OTHER, FAR = 'LightBuilder', 'LampReader', 'RootReader', 'DistantReader'
FULL = (1 << 18) - 1
DARK = bytes(2048)
TORCH = {(-1, 221, -1): 14, (0, 221, -1): 13, (-1, 221, 0): 13, (0, 221, 0): 12,
         (-1, 224, -1): 11, (-1, 234, -1): 1, (-1, 235, -1): 0}
SHADOW = {(-1, 220, -1): 0, (-1, 221, -1): 15, (-1, 219, -1): 14,
          (-1, 162, -1): 14, (0, 220, 0): 15, (-1, 219, 0): 15, (0, 162, -1): 15}
EDGES = {(8, 255, 8): 15, (8, 0, 8): 15}


def update(body, dim=None):
    def number():
        nonlocal pos
        value, pos = fp.read_vi(body, pos)
        return value

    def signed():
        return struct.unpack('>i', struct.pack('>I', number()))[0]

    pos = 0
    key = (signed(), signed())
    masks = []
    for _ in range(4):
        size = number()
        check(size in (0, 1), 'mask size', size)
        value = struct.unpack_from('>Q', body, pos)[0] if size else 0
        pos += size * 8
        check(value & ~FULL == 0, 'overworld bit in side light mask', hex(value))
        masks.append(value)
    sky, data, no_sky, dark = masks
    check(not (data & dark or sky & no_sky) and any(masks), 'invalid live light masks', masks)
    if dim == 1:
        check(not sky and not no_sky, 'Nether received sky update', masks)

    def read_layers(mask, empty):
        check(number() == mask.bit_count(), 'light array count', masks)
        layers = {}
        nonlocal pos
        for i in range(18):
            if empty & (1 << i):
                layers[i] = DARK
            if mask & (1 << i):
                check(number() == len(DARK), 'light array length')
                layers[i] = body[pos:pos + len(DARK)]
                check(len(layers[i]) == len(DARK) and layers[i] != DARK, 'empty array not encoded in mask')
                pos += len(DARK)
        return layers

    sky_layers = read_layers(sky, no_sky)
    blocks = read_layers(data, dark)
    check(pos == len(body), 'light packet tail')
    return key, blocks, sky_layers


def full(body, dim):
    parsed = parse_chunk_payload(body, decode_blocks=False, section_count=16)

    def layers(name):
        data, dark = parsed[name + '_mask'], parsed[name + '_empty']
        check((data | dark) == FULL and not (data & dark), 'incomplete light', name, data, dark)
        arrays = parsed[name + '_arrays']
        check(len(arrays) == data.bit_count(), 'missing array', name)
        return {i: DARK if dark & (1 << i) else arrays[i] for i in range(18)}

    sky = layers('sky')
    if dim == 1:
        check(not parsed['sky_mask'], 'Nether received skylight')
    else:
        check(sky[17] == bytes([255]) * 2048, 'End top sky border')
    return (parsed['cx'], parsed['cz']), layers('block'), sky


def levels(cache, markers):
    result = {}
    for x, y, z in markers:
        layer = cache.get((x >> 4, z >> 4), {}).get(1 + (y >> 4))
        if layer is not None:
            result[x, y, z] = nibble_get(layer, x & 15, y & 15, z & 15)
    return result


def wait_lights(bot, start, want, dim, *, initial=False, sky=False):
    cache = {}
    offset = start
    deadline = time.monotonic() + 20
    while True:
        end = len(bot.packets)
        for pid, body, _ in bot.packets[offset:end]:
            if pid == (0x2c if initial else 0x2f):
                key, blocks, sun = (full if initial else update)(body, dim)
                layers = sun if sky else blocks
                cache.setdefault(key, {}).update(layers)
        offset = end
        actual = levels(cache, want)
        if want == actual:
            return cache
        check(time.monotonic() < deadline, bot.name, 'initial' if initial else 'live',
              'incorrect skylight' if sky else 'incorrect block light', want, actual, sorted(cache), bot.error)
        time.sleep(.025)


def edit(bot, pos, block):
    command(bot, '/setblock ' + ' '.join(map(str, pos)) + ' ' + block, 'Changed the block')


def phase(args, out, restart, reference):
    label = 'restart' if restart else 'initial'
    with server(out, args, label, ADMIN) as (bot, join):
        near, other, far = join(NEAR), join(OTHER), join(FAR)
        for client in (bot, near, other, far):
            fp.wait_initial_sync(client)
        root_start = len(other.packets)
        for dim in (1, 2):
            travel(far, dim, 644.5)
            far_start = len(far.packets)
            starts = []
            for client in (bot, near):
                starts.append(len(client.packets))
                travel(client, dim, 4.5 if client is bot else 5.5)
            if not restart:
                for client, start in zip((bot, near), starts):
                    wait_lights(client, start, dict.fromkeys(SHADOW, 15 if dim == 2 else 0),
                                dim, initial=True, sky=True)
                starts = [len(c.packets) for c in (bot, near)]
                edit(bot, (-1, 220, -1), 'stone')
                edit(bot, (-1, 221, -1), 'torch')
                for pos in EDGES:
                    edit(bot, pos, 'glowstone')
            observed = []
            for client, start in zip((bot, near), starts):
                lit = wait_lights(client, start, TORCH | EDGES, dim, initial=restart)
                # Compare all transmitted block-light bytes for the two affected
                # upper sections, not only the sampled nibbles.
                observed.append({(x, z, i): lit[x, z][i] for x in (-1, 0) for z in (-1, 0)
                                 for i in (14, 15)})
                if dim == 2:
                    sun = wait_lights(client, start, SHADOW, dim, initial=restart, sky=True)
                    observed[-1].update({(x, z, -i): sun[x, z][i]
                                         for x in (-1, 0) for z in (-1, 0) for i in (11, 12, 13, 14)})
            check(observed[0] == observed[1], 'near viewer differed', dim)
            if not restart:
                reference[dim] = observed[0]
            else:
                check(observed[0] == reference[dim], 'full chunk differs from live light', dim)
                starts = [len(c.packets) for c in (bot, near)]
                edit(bot, (-1, 221, -1), 'air')
                for client, start in zip((bot, near), starts):
                    cleared = wait_lights(client, start, dict.fromkeys(TORCH, 0), dim)
                    for x, z, i in reference[dim]:
                        if i > 0:
                            check(cleared[x, z][i] == DARK, 'old torch survived removal', x, z, i)
                if dim == 2:
                    starts = [len(c.packets) for c in (bot, near)]
                    edit(bot, (-1, 220, -1), 'air')
                    for client, start in zip((bot, near), starts):
                        wait_lights(client, start, dict.fromkeys(SHADOW, 15), dim, sky=True)
            for client, start in ((far, far_start), (other, root_start)):
                command(client, '/list', ADMIN)
                leaked = [update(b)[0] for p, b, _ in client.packets[start:] if p == 0x2f]
                check(not leaked, 'received unrelated update', client.name, leaked)
            print('PASS', label, dim, 'sky, corner torch, y=0/255, viewers and masks', flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'dimension-light', ADMIN)
    (out / 'plugins').mkdir()
    ops = json.loads((out / 'ops.json').read_text())
    for name in (NEAR, FAR):
        ops.append(dict(ops[0], name=name, uuid=str(uuid.UUID(bytes=fp.offline_uuid(name)))))
    (out / 'ops.json').write_text(json.dumps(ops), encoding='utf8')
    reference = {}
    phase(args, out, False, reference)
    phase(args, out, True, reference)
    size = sum(len(v) * len(DARK) for v in reference.values())
    (out / 'result.json').write_text(json.dumps({'pass': True, 'sessions': 8,
            'live_reload_bytes_per_viewer': size, 'dimensions': [1, 2]}, indent=2) + '\n')
    print('PASS', size, 'bytes per viewer', out / 'result.json')


if __name__ == '__main__':
    main()
