"""Small synthetic named-NBT fixture shared by structure and native container probes."""
from __future__ import annotations

import gzip
from pathlib import Path
import struct


def _text(value):
    raw = value.encode('ascii')
    return struct.pack('>H', len(raw)) + raw


def _field(key, payload, kind=10):
    return bytes([kind]) + _text(key) + payload


def _int(key, value):
    return _field(key, struct.pack('>i', value), 3)


def _str(key, value):
    return _field(key, _text(value), 8)


def _list(key, values, kind=10):
    return _field(key, struct.pack('>Bi', kind, len(values)) + b''.join(values), 9)


def _pos(key, *pos):
    return _list(key, [struct.pack('>i', n) for n in pos], 3)


def opaque_stack_payload():
    """A named stack payload with a component Java does not recognize."""
    return _field('', _field('components', _str('probe:opaque', 'keep-me') + b'\0') + b'\0')


def container_payload(*, slot=1, count=4, item='apple', kind='barrel', legacy=False,
                      duplicate=False, loot=False):
    amount = _field('Count', bytes([count]), 1) if legacy else _int('count', count)
    known = (_field('Slot', bytes([slot]), 1) + _str('id', 'minecraft:' + item) + amount
             + _field('components', _field('minecraft:custom_data', _int('marker', 52) + b'\0') + b'\0')
             + b'\0')
    opaque = (_field('Slot', bytes([slot if duplicate else 3]), 1)
              + _str('id', 'minecraft:stone') + _int('count', 2) + opaque_stack_payload()[3:])
    entity = (_str('id', 'minecraft:' + kind) + _int('x', -70) + _int('y', -39) + _int('z', -60)
              + _str('probe:extra', 'kept') + _list('Items', [known, opaque]))
    if loot:
        entity += _str('LootTable', 'probe:no_table')
    return _field('', entity + b'\0')


def write_container_templates(world: Path):
    folder = world / 'datapacks' / 'r19place' / 'data' / 'r19place' / 'structure'
    folder.mkdir(parents=True, exist_ok=True)

    def template(name, **opts):
        blocks = [_pos('pos', 0, 0, 0) + _int('state', 0) + b'\0',
                  _pos('pos', 1, 0, 0) + _int('state', 1)
                  + _field('nbt', container_payload(**opts)[3:]) + b'\0']
        palette = [_str('Name', 'minecraft:' + key) + b'\0' for key in ('stone', 'barrel')]
        raw = _field('', _pos('size', 2, 1, 1) + _list('palette', palette)
                     + _list('blocks', blocks) + b'\0')
        (folder / (name + '.nbt')).write_bytes(gzip.compress(raw))

    template('items')
    template('items_legacy', legacy=True)
    template('items_duplicate', duplicate=True)
    template('items_count', count=65)
    template('items_type', kind='chest')
    template('items_id', item='invalid_probe_item')
    template('items_slot', slot=27)
    template('items_loot', loot=True)

def write_palette_templates(world: Path):
    """An alternate palette and three individually valid templates over the shared NBT budget."""
    import json
    root = world / 'datapacks' / 'r19place' / 'data' / 'r19place'
    folder = root / 'structure'
    pools = root / 'worldgen' / 'template_pool'
    atom = _pos('pos', 0, 0, 0) + _int('state', 0) + b'\0'

    def oriented(name, **props):
        entry = _str('Name', 'minecraft:' + name)
        if props:
            entry += _field('Properties', b''.join(_str(k, v) for k, v in props.items()) + b'\0')
        return entry + b'\0'

    # The first stair intentionally lacks a facing. Resolve its default before transforming.
    palette = [oriented('stone'), oriented('oak_stairs'), oriented('rail', shape='north_east'),
               oriented('oak_fence', north='true'), oriented('oak_stairs', facing='north', shape='inner_left'),
               oriented('oak_log', axis='x')]
    blocks = [_pos('pos', x, y, 0) + _int('state', 0 if y == 0 else x + 1) + b'\0'
              for y in range(2) for x in range(5)]
    raw = _field('', _pos('size', 5, 2, 1) + _list('palette', palette) + _list('blocks', blocks) + b'\0')
    (folder / 'directions.nbt').write_bytes(gzip.compress(raw))

    def layout(*names):
        entries = [_str('Name', 'minecraft:' + n) + b'\0' for n in names]
        return struct.pack('>Bi', 10, len(entries)) + b''.join(entries)

    def write(name, palettes, blocks=(atom,), extra=b''):
        raw = _field('', _pos('size', 1, 1, 1) + _list('palettes', palettes, 9)
                     + _list('blocks', blocks) + extra + b'\0')
        (folder / (name + '.nbt')).write_bytes(gzip.compress(raw))

    def pool(name, elements):
        data = {'fallback': 'minecraft:empty', 'elements': [
            {'weight': weight, 'element': {'element_type': 'minecraft:single_pool_element',
                                           'location': 'r19place:' + location}}
            for location, weight in elements]}
        (pools / (name + '.json')).write_text(json.dumps(data), encoding='utf8')

    variants = [layout('stone'), layout('diamond_block')]
    write('multi', variants)
    write('multi_bad', [variants[0], layout('stone', 'diamond_block')])
    write('multi_dup', variants, [atom, atom])
    extra = _field('metadata', struct.pack('>Bi', 1, 180000) + b'\x00' * 180000, 9)
    for name in ('many_a', 'many_b', 'many_c'):
        write(name, variants, extra=extra)
    pool('over_budget', [(name, 1) for name in ('many_a', 'many_b', 'many_c')])
    pool('weights', [('multi', 2147483647), ('place_test', 2147483646), ('jig_start', 1)])
    pool('weight_overflow', [('jig_start', 4294967297)])
