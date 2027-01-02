"""Read/write old tipped effects and validate sparse mob timers through the public native ABI."""
from __future__ import annotations

import argparse
import ctypes as ct
from pathlib import Path
import struct
import tempfile
import zlib


def world_file(version, *states, position=(97.5, 172., 61.5), species=(b'cow', 30, 10., 2)):
    name, wire, hp, origin = species
    data = bytearray(version + struct.pack('<iBI', 0, 5, len(states)))
    for state in states:
        # Storage fixtures default to an unloaded chunk. The tick benchmark overrides the location.
        data.extend(struct.pack(f'<H{len(name)}si7d2fiiBiiHBB3H16si', len(name), name, wire, *position,
                                0., 0., 0., hp, 0., 0., 450, 0, 1, 0, 0, 0, 0, origin, 0, 0, 0, bytes(16), 0))
        data.extend(state)
    return bytes(data) + struct.pack('<I', zlib.crc32(data))


def effect(key, amplifier, ticks):
    return struct.pack('<BBH', key, amplifier, ticks)


def command_effect(key, amplifier, flags, ticks):
    return struct.pack('<BBBi', key, amplifier, flags, ticks)


def storage(library: Path, out: Path):
    host = ct.CDLL(str(library.resolve(strict=True)))
    host.mc_store_create.argtypes, host.mc_store_create.restype = [], ct.c_void_p
    host.mc_store_destroy.argtypes, host.mc_store_destroy.restype = [ct.c_void_p], None
    host.mc_mobs_init.argtypes, host.mc_mobs_init.restype = [ct.c_void_p], ct.c_int
    host.mc_mobs_shutdown.argtypes, host.mc_mobs_shutdown.restype = [], None
    for action in (host.mc_mobs_load, host.mc_mobs_save):
        action.argtypes, action.restype = [ct.c_char_p], ct.c_int
    legacy, latest = b'MCMOBS9\n', b'MCMOB12\n'
    arrow = struct.pack('<BHHH', 2, 600, 100, 599)
    fast = effect(0, 1, 1800)
    stronger = b'\x10\x03' + fast + effect(1, 3, 400) + effect(18, 1, 433)
    wide = b'MCMOB13\n'
    infinite = command_effect(0, 255, 1, -1)
    custom = b'\x20\x03' + infinite + command_effect(23, 0, 2, -1) + command_effect(25, 9, 6, 18000000)
    trial = b'MCMOB14\n'
    slime = (b'slime', 117, 4., 7)
    fish = (b'silverfish', 114, 8., 7)
    good = {
        'trial_slime': (1, world_file(trial, b'\x00', species=slime)),
        'trial_fish': (2, world_file(trial, custom, stronger, species=fish)),
        'deferred': (1, world_file(wide, b'\x20\x01' + command_effect(6, 3, 14, 0))),
        'extended_mixed': (4, world_file(wide, arrow, stronger, b'\x00', custom)),
        'extended_limits': (1, world_file(wide, b'\x20\x01' + command_effect(18, 0, 4, 2147483647))),
        'instant_timed': (1, world_file(wide, b'\x20\x01' + command_effect(6, 0, 6, 1))),
        'tipped': (1, world_file(legacy, arrow)),
        'combined': (3, world_file(latest, arrow, stronger, b'\x00')),
        'long': (1, world_file(latest, b'\x10\x01' + effect(11, 0, 9600))),
    }
    # CRC-correct malformed inputs must fail before publication. Failure
    # also disables saves to that dimension until a valid file is loaded.
    bad = {
        'trial_old': world_file(wide, b'\x00', species=slime),
        'trial_id': world_file(trial, b'\x00', species=(b'slime', 114, 4., 7)),
        'trial_species': world_file(trial, b'\x00', species=(b'cow', 30, 2., 7)),
        'trial_max_hp': world_file(trial, b'\x00', species=(b'slime', 117, 4.1, 7)),
        'trial_bad_fish': world_file(trial, b'\x00', species=(b'silverfish', 114, 8.1, 7)),
        'trial_malformed': world_file(trial, custom, stronger[:-1], species=fish),
        'wide_in_v12': world_file(latest, custom),
        'wide_in_v9': world_file(legacy, custom),
        'wide_duplicate_form': world_file(wide, b'\x30' + custom[1:] + stronger[1:]),
        'wide_duplicate_key': world_file(wide, b'\x20\x02' + infinite * 2),
        'wide_truncated': world_file(wide, custom[:-1]),
        'wide_empty': world_file(wide, b'\x20\x00'),
        'wide_overflow': world_file(wide, b'\x20\xff'),
        'wide_zero_ticks': world_file(wide, b'\x20\x01' + command_effect(1, 0, 6, 0)),
        'wide_negative_ticks': world_file(wide, b'\x20\x01' + command_effect(1, 0, 6, -2)),
        'wide_unrecognized': world_file(wide, b'\x20\x01' + command_effect(255, 0, 6, -1)),
        'wide_bad_flags': world_file(wide, b'\x20\x01' + command_effect(1, 0, 8, -1)),
        'wide_bad_legacy_row': world_file(wide, custom, b'\x10\x01' + effect(6, 0, 1)),
        'not_supported_by_old_loader': world_file(legacy, stronger),
        'old_overflow': world_file(legacy, struct.pack('<BHHH', 2, 601, 1, 1)),
        'duplicate_form': world_file(latest, bytes([18]) + arrow[1:] + stronger[1:]),
        'duplicate_key': world_file(latest, b'\x10\x02' + fast * 2),
        'partial': world_file(latest, stronger[:-1]),
        'oversized': world_file(latest, b'\x10\xff'),
        'empty': world_file(latest, b'\x10\x00'),
        'zero_ticks': world_file(latest, b'\x10\x01' + effect(1, 0, 0)),
        'long_ticks': world_file(latest, b'\x10\x01' + effect(1, 0, 9601)),
        'high_amp': world_file(latest, b'\x10\x01' + effect(1, 255, 250)),
        'unknown': world_file(latest, b'\x10\x01' + effect(255, 1, 10)),
        'instant': world_file(latest, b'\x10\x01' + effect(6, 0, 1)),
        'trailing': world_file(latest, stronger + b'\x00'),
    }
    out.mkdir(exist_ok=True, parents=True)
    world = host.mc_store_create()
    assert world, 'store'
    try:
        with tempfile.TemporaryDirectory(prefix='potion-storage-', dir=out.resolve()) as folder:
            root = folder.encode('utf-8')
            path = Path(folder) / 'mobs.dat'
            for name, (count, expected) in [*good.items(), *((key, (-1, val)) for key, val in bad.items())]:
                assert host.mc_mobs_init(world) == 0
                path.write_bytes(expected)
                loaded = host.mc_mobs_load(root)
                assert loaded == count, (name, 'read', loaded, count)
                saved = host.mc_mobs_save(root)
                assert saved == count and path.read_bytes() == expected, (name, 'save', count, saved)
    finally:
        host.mc_mobs_shutdown()
        host.mc_store_destroy(world)
    print('PASS', len(good), 'exact old + new round trips,', len(bad), 'reject and preserve', flush=True)
    return {'round_trips': sorted(good), 'rejections': sorted(bad)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--library', type=Path, required=True)
    parser.add_argument('--out', type=Path, default=Path('build'))
    args = parser.parse_args()
    storage(args.library, args.out)
