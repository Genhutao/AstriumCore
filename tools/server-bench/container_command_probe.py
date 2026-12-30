#!/usr/bin/env python3
"""Exercise the command snapshot and atomic Items commit on disposable region files.

No server, networking or JVM required. Tests go through the exported C ABI, the
authoritative block-entity repository and its normal Anvil save/reload path.
"""
from __future__ import annotations

import argparse
import ctypes as ct
import os
from pathlib import Path
import shutil
import struct
from tempfile import TemporaryDirectory

from container_round2_probe import DEFAULT_DLL, configure_ctypes, find_region, nbt_potion_payload


class Slot(ct.Structure):
    _fields_ = [('item', ct.c_char_p), ('count', ct.c_int), ('source', ct.c_int)]


class Payload(ct.Structure):
    _fields_ = [('data', ct.c_char_p), ('length', ct.c_int)]


def bind(dll):
    lib = configure_ctypes(dll)
    p, i, s, u64 = ct.c_void_p, ct.c_int, ct.c_char_p, ct.c_uint64
    lib.mc_be_data_snbt_versioned.argtypes = [
        p, i, i, i, s, i, s, i, s, i, ct.POINTER(u64), ct.POINTER(i)]
    lib.mc_be_data_snbt_versioned.restype = i
    lib.mc_container_commit_items.argtypes = [p, i, i, i, u64, ct.POINTER(Slot), i]
    lib.mc_container_commit_items.restype = i
    lib.mc_container_commit_items_with_payloads.argtypes = [
        p, i, i, i, u64, ct.POINTER(Slot), i, ct.POINTER(Payload)]
    lib.mc_container_commit_items_with_payloads.restype = i
    slot = [i, i, i, u64, i]
    lib.mc_container_command_payload.argtypes = [p, *slot, p, i]
    lib.mc_container_command_payload.restype = i
    lib.mc_container_command_replace.argtypes = [p, *slot, s, i, p, i]
    lib.mc_container_command_replace.restype = i
    lib.mc_container_command_copy.argtypes = [p, *slot, *slot]
    lib.mc_container_command_copy.restype = i
    lib.mc_store_compare_blocks.argtypes = [p] + [i] * 10
    lib.mc_store_compare_blocks.restype = i
    lib.mc_command_blocks_read.argtypes = [p] + [i] * 6 + [ct.POINTER(ct.c_int64), i]
    lib.mc_command_blocks_read.restype = i
    lib.mc_command_blocks_apply.argtypes = [p, ct.POINTER(ct.c_int64), i, i]
    lib.mc_command_blocks_apply.restype = i
    lib.mc_command_templates_apply.argtypes = [p, ct.POINTER(ct.c_int64), i, p, i]
    lib.mc_command_templates_apply.restype = i
    return lib


def run(lib, region):
    total = 0

    def check(label, ok):
        nonlocal total
        if not ok:
            raise AssertionError(label)
        total += 1
        print(f'[container-command] PASS {label}')

    def load():
        handle = lib.mc_store_create()
        if not handle:
            raise RuntimeError('store creation failed')
        if lib.mc_store_load_region(handle, os.fsencode(region), 0, 0, 2, 2, None) != 0:
            lib.mc_store_destroy(handle)
            raise RuntimeError('region load failed')
        return handle

    def place(pos, kind):
        state = lib.mc_reg_block_default_state(lib.mc_reg_find_block(kind.encode()))
        if (kind != 'air' and not state) or lib.mc_store_set(store, *pos, state) != 1:
            raise RuntimeError(f'cannot place {kind} at {pos}')
        if lib.mc_store_commit(store) != 1:
            raise RuntimeError(f'cannot commit {kind} at {pos}')

    def snapshot(pos, capacity=8192):
        text, error = ct.create_string_buffer(capacity), ct.create_string_buffer(256)
        rev, size = ct.c_uint64(111), ct.c_int(11)
        rc = lib.mc_be_data_snbt_versioned(store, *pos, text, len(text), None, 0,
                                            error, len(error), ct.byref(rev), ct.byref(size))
        if rc == 0:
            return rev.value, size.value, text.value.decode()
        if rev.value or size.value:
            raise AssertionError('invalid snapshot leaked a usable version')
        return rc, 0, error.value.decode()

    def put(pos, slot, item, count, payload=b''):
        buf = (ct.c_ubyte * len(payload)).from_buffer_copy(payload)
        rc = lib.mc_container_set_slot_nbt(store, *pos, slot, item, count, buf, len(buf))
        if rc:
            raise RuntimeError(f'set_slot_nbt rc={rc}')

    def get(pos, slot):
        name, payload = ct.create_string_buffer(256), (ct.c_ubyte * 4096)()
        count, size = ct.c_int(), ct.c_int()
        rc = lib.mc_container_get_slot_nbt(store, *pos, slot, name, len(name),
                                           ct.byref(count), payload, len(payload), ct.byref(size))
        if rc:
            raise RuntimeError(f'get_slot_nbt rc={rc}')
        return name.value, count.value, bytes(payload[:size.value])

    def replace(pos, rev, slot, item, count, payload=b''):
        buf = (ct.c_ubyte * len(payload)).from_buffer_copy(payload)
        return lib.mc_container_command_replace(store, *pos, rev, slot, item, count, buf, len(buf))

    def copy(dest, rev, slot, src, source_revision, source_slot):
        return lib.mc_container_command_copy(store, *dest, rev, slot, *src, source_revision, source_slot)

    def payload(pos, rev, slot, capacity):
        buf = (ct.c_ubyte * capacity)()
        rc = lib.mc_container_command_payload(store, *pos, rev, slot, buf, capacity)
        return rc, bytes(buf)

    def commit(pos, revision, size, edits):
        slots = (Slot * size)(*(Slot(None, 0, -1) for _ in range(size)))
        for slot, entry in edits.items():
            slots[slot] = Slot(*entry)
        return lib.mc_container_commit_items(store, *pos, revision, slots, size)

    def commit_payloads(pos, revision, size, edits, payloads):
        slots = (Slot * size)(*(Slot(None, 0, -1) for _ in range(size)))
        for slot, entry in edits.items():
            slots[slot] = Slot(*entry)
        parts = None
        if payloads is not None:
            parts = (Payload * size)()
            for slot, value in payloads.items():
                parts[slot] = Payload(*value) if isinstance(value, tuple) else Payload(value, len(value))
        return lib.mc_container_commit_items_with_payloads(store, *pos, revision, slots, size, parts)

    def compare(src, dst, size=(1, 1, 1), mode=0):
        return lib.mc_store_compare_blocks(store, *src, *dst, *size, mode)

    left, right = (11, 256, 15), (19, 256, 15)
    chest, brew, barrel = (4, 241, 4), (6, 241, 4), (8, 241, 4)
    potion, stone = b'minecraft:potion', b'minecraft:stone'
    healing = nbt_potion_payload('minecraft:healing')
    water = nbt_potion_payload('minecraft:water')
    store = load()
    try:
        packaged = (11, 241, 7)
        place(packaged, 'barrel')
        put(packaged, 1, potion, 1, healing)
        before = snapshot(packaged)
        rows = {1: (potion, 1, 1), 3: (potion, 1, -1), 4: (stone, 6, -1), 26: (potion, 1, -1)}
        body = {3: water, 26: healing}
        for label, candidate in [
            ('null_views', None), ('old_source', {1: water}), ('empty_slot', {5: healing}),
            ('negative_length', {26: (b'', -1)}), ('null_payload', {26: (None, 3)}),
            ('sum_exceeded', {3: (b'\0' * (2 * 1024 * 1024), 2 * 1024 * 1024), 26: healing}),
            ('incomplete', {**body, 26: healing[:-1]}), ('trailing', {**body, 26: healing + b'\0'}),
            ('overrides_count', {**body, 26: b'\x0a\0\0\x03\0\x05count\0\0\0\x03\0'}),
            ('overrides_slot', {**body, 26: b'\x0a\0\0\x01\0\x04Slot\x05\0'}),
        ]:
            check('payload_batch_reject_' + label,
                  commit_payloads(packaged, *before[:2], rows, candidate) == -1
                  and snapshot(packaged) == before and get(packaged, 1) == (potion, 1, healing)
                  and get(packaged, 3)[1] == 0 and get(packaged, 4)[1] == 0)
        check('payload_batch_stack_limit', commit_payloads(packaged, *before[:2],
              {**rows, 26: (potion, 2, -1)}, body) == -1 and snapshot(packaged) == before)
        check('payload_batch_publish', commit_payloads(packaged, *before[:2], rows, body) == 0
              and get(packaged, 1) == (potion, 1, healing) and get(packaged, 3) == (potion, 1, water)
              and get(packaged, 4) == (stone, 6, b'') and get(packaged, 26) == (potion, 1, healing))
        check('payload_batch_single_revision', commit_payloads(packaged, *before[:2], rows, body) == -2
              and get(packaged, 3) == (potion, 1, water))

        check('compare_max_volume', compare((0, 256, 0), (0, 256, 0), (32, 32, 32)) == 32768)
        check('compare_cross_chunk', compare((0, 256, 0), (0, 288, 0), (32, 32, 32)) == 32768)
        check('compare_air_masked', compare(left, right, (13, 3, 4), 1) == 0)
        for label, src, dst, size, mode, expected in (
            ('negative_size', left, right, (-1, 2, 3), 0, -2),
            ('zero_size', left, right, (1, 0, 1), 0, -2),
            ('volume', left, right, (32, 32, 33), 0, -2),
            ('overflow', left, right, (2147483647, 2147483647, 2147483647), 0, -2),
            ('high_source', (2147483647, 256, 1), right, (8, 1, 1), 0, -2),
            ('low_dest', left, (-2147483648, 256, 1), (1, 1, 1), 0, -2),
            ('bad_mode', left, right, (1, 1, 1), 2, -2),
            ('above', left, (1, 319, 1), (1, 2, 1), 1, -2),
            ('below', (1, -65, 1), right, (1, 1, 1), 1, -2),
            ('absent_source', (32, 256, 0), right, (1, 1, 1), 0, -3),
            ('absent_masked_dest', left, (31, 256, 0), (2, 1, 1), 1, -3),
            ('absent_identical', (32, 256, 0), (32, 256, 0), (1, 1, 1), 0, -3),
        ):
            check('compare_reject_' + label, compare(src, dst, size, mode) == expected)
        place(left, 'barrel')
        check('compare_state_different', compare(left, right) == -1)
        check('compare_directional_mask', compare(right, left, mode=1) == 0 and compare(left, right, mode=1) == -1)
        place(right, 'barrel')
        check('compare_empty_barrels', compare(left, right) == 1)
        put(left, 2, potion, 1, healing)
        check('compare_slot_different', compare(left, right) == -1)
        put(right, 2, potion, 1, water)
        check('compare_component_different', compare(left, right) == -1)
        put(right, 2, potion, 1, healing)
        stamp = snapshot(left)
        check('compare_exact_payload', compare(left, right, (3, 3, 3)) == 27)
        check('compare_masked_payload', compare(left, right, (3, 3, 3), 1) == 1)
        check('compare_no_version_change', snapshot(left) == stamp)
        place(chest, 'chest')
        place(brew, 'brewing_stand')
        place(barrel, 'barrel')
        rev, slots, text = snapshot(chest)
        check('empty_snapshot', rev > 0 and slots == 27 and 'Items:[]' in text)
        check('small_buffer_has_no_version', snapshot(chest, 1)[:2] == (-2, 0))
        check('only_matching_position', commit(barrel, rev, slots, {0: (stone, 1, -1)}) == -2)
        check('size_mismatch', commit(chest, rev, slots - 1, {0: (stone, 1, -1)}) == -1)
        check('empty_noop_is_stable', commit(chest, rev, slots, {}) == 0
              and snapshot(chest) == (rev, slots, text))

        put(chest, 0, potion, 1, healing)
        put(chest, 1, potion, 1, water)
        check('concurrent_writer_rejects_stale', commit(chest, rev, slots, {}) == -2
              and get(chest, 0) == (potion, 1, healing))
        rev, slots, text = snapshot(chest)
        moved = {2: (potion, 1, 1), 8: (potion, 1, 0), 14: (stone, 6, -1)}
        for label, bad in [
            ('duplicate_origin', (potion, 1, 1)),
            ('origin_wrong_type', (stone, 1, 0)),
            ('origin_out_of_bounds', (potion, 1, 27)),
            ('origin_empty', (potion, 1, 6)),
            ('new_item_negative', (stone, -1, -1)),
            ('invalid_stack_size', (stone, 65, -1)),
            ('invalid_item_id', (b'bad id', 3, -1)),
            ('invalid_air_item', (b'minecraft:air', 1, -1)),
            ('invalid_empty_stack', (stone, 0, -1)),
        ]:
            check('atomic_' + label, commit(chest, rev, slots, {**moved, 26: bad}) == -1
                  and snapshot(chest) == (rev, slots, text)
                  and get(chest, 0)[2] == healing and get(chest, 1)[2] == water)

        check('move_and_insert', commit(chest, rev, slots, moved) == 0
              and get(chest, 2) == (potion, 1, water) and get(chest, 8) == (potion, 1, healing)
              and get(chest, 0)[1] == get(chest, 1)[1] == 0 and get(chest, 14)[1] == 6)
        check('success_invalidates_version', commit(chest, rev, slots, moved) == -2)
        final_rev = snapshot(chest)[0]
        check('count_change_while_swapping', commit(chest, final_rev, slots, {
            2: (potion, 1, 8), 8: (potion, 1, 2), 14: (stone, 17, 14)}) == 0
              and get(chest, 2)[2] == healing and get(chest, 8)[2] == water
              and get(chest, 14) == (stone, 17, b''))
        rev, size, text = snapshot(brew)
        check('brewing_has_fuel_slot', size == 5)
        check('brewing_invalid_fuel_undoes_bottle', commit(brew, rev, size, {
            0: (potion, 1, -1), 4: (stone, 1, -1)}) == -1 and snapshot(brew) == (rev, size, text))
        check('brewing_valid_fuel', commit(brew, rev, size, {
            0: (potion, 1, -1), 4: (b'minecraft:blaze_powder', 5, -1)}) == 0)
        rev, size, _ = snapshot(barrel)
        place(barrel, 'air')
        place(barrel, 'barrel')
        check('replacement_invalidates_version', commit(barrel, rev, size, {
            0: (stone, 1, -1)}) == -2 and get(barrel, 0)[1] == 0)

        # Versioned single-slot reads and copies must also preserve non-projected fields.
        source_rev = snapshot(chest)[0]
        target_rev = snapshot(barrel)[0]
        check('payload_short_buffer_no_partial_copy',
              payload(chest, source_rev, 2, 3) == (len(healing), bytes(3)))
        check('payload_exact', payload(chest, source_rev, 8, len(water)) == (len(water), water))
        check('payload_empty', payload(chest, source_rev, 14, 0) == (0, b''))
        check('payload_stale', payload(chest, final_rev, 2, 0)[0] == -2)
        check('payload_bad_slot', payload(chest, source_rev, 27, 0)[0] == -1)
        check('copy_stale_source', copy(barrel, target_rev, 1, chest, final_rev, 2) == -2)
        check('copy_stale_target', copy(barrel, rev, 1, chest, source_rev, 2) == -2)
        check('copy_bad_source', copy(barrel, target_rev, 1, chest, source_rev, -1) == -1)
        check('copy_bad_target', copy(barrel, target_rev, 27, chest, source_rev, 2) == -1)
        check('copy_rejections_are_stable', snapshot(barrel)[0] == target_rev and get(barrel, 1)[1] == 0)
        check('copy_cross_retains_source', copy(barrel, target_rev, 1, chest, source_rev, 2) == 0
              and get(chest, 2) == get(barrel, 1) == (potion, 1, healing)
              and snapshot(chest)[0] == source_rev)
        rev = snapshot(barrel)[0]
        check('copy_self_noop', copy(barrel, rev, 1, barrel, rev, 1) == 0 and snapshot(barrel)[0] == rev)
        check('copy_same_container', copy(barrel, rev, 2, barrel, rev, 1) == 0
              and get(barrel, 1) == get(barrel, 2) == (potion, 1, healing))
        rev = snapshot(barrel)[0]
        check('copy_empty_clears', copy(barrel, rev, 2, chest, source_rev, 1) == 0
              and get(barrel, 2) == (b'', 0, b''))
        rev = snapshot(barrel)[0]
        for label, bad_id, bad_count, bad_payload in [
                ('junk', potion, 1, b'invalid'),
                ('trailing', potion, 1, healing + b'x'),
                ('slot_injection', potion, 1, b'\x0a\0\0\x01\0\x04Slot\x03\0'),
                ('empty_with_payload', None, 0, water),
                ('bad_count', potion, 65, water),
                ('air', b'minecraft:air', 1, b'')]:
            check('replace_reject_' + label, replace(barrel, rev, 1, bad_id, bad_count, bad_payload) == -1
                  and snapshot(barrel)[0] == rev and get(barrel, 1)[2] == healing)
        check('replace_payload', replace(barrel, rev, 3, potion, 1, water) == 0
              and get(barrel, 3) == (potion, 1, water))
        check('replace_stale', replace(barrel, rev, 3, stone, 1) == -2 and get(barrel, 3)[2] == water)
        rev = snapshot(barrel)[0]
        opaque = b'\x0a\0\0\x07\0\x06opaque\0\0\x06\0' + bytes(range(256)) * 6 + b'\0'
        check('replace_large_opaque', replace(barrel, rev, 7, stone, 1, opaque) == 0)
        rev = snapshot(barrel)[0]
        check('read_large_opaque', payload(barrel, rev, 7, len(opaque)) == (len(opaque), opaque))
        check('copy_large_opaque', copy(chest, source_rev, 20, barrel, rev, 7) == 0
              and get(chest, 20) == (stone, 1, opaque))
        brew_rev = snapshot(brew)[0]
        check('copy_wrong_fuel_rejected', copy(brew, brew_rev, 4, barrel, rev, 1) == -1
              and snapshot(brew)[0] == brew_rev and get(brew, 4)[0] == b'minecraft:blaze_powder')
        # Event-safe region reads and conditional bulk writes. Each failure checks
        # the unrelated first target to catch a partially applied prefix.
        first, second, third = (15, 246, 4), (16, 246, 4), (17, 246, 4)
        candidate = (15, 247, 4)

        def state(name):
            idx = lib.mc_reg_find_block(name.encode())
            if idx < 0:
                raise AssertionError(name)
            return lib.mc_reg_block_default_state(idx)

        def read_blocks(pos, size=(1, 1, 1), capacity=2):
            out = (ct.c_int64 * capacity)(*([-9] * capacity))
            count = lib.mc_command_blocks_read(store, *pos, *size, out, capacity)
            return count, tuple(out)

        def read_cell(pos):
            count, data = read_blocks(pos)
            if count != 1:
                raise AssertionError((pos, count))
            return data

        def pack(pos):
            x, y, z = pos
            return ct.c_int64(((x & 0x3ffffff) << 38) | ((z & 0x3ffffff) << 12) | (y & 0xfff)).value

        def row(pos, after=None, source=None):
            before, revision = read_cell(pos)
            if source is None:
                return (pack(pos), before, revision, after, -(1 << 63), 0)
            new, version = read_cell(source)
            return (pack(pos), before, revision, new, pack(source), version)

        def apply(*rows, destroy=0):
            flat = (ct.c_int64 * (len(rows) * 6))(*(n for values in rows for n in values))
            return lib.mc_command_blocks_apply(store, flat, len(rows), destroy)

        for label, pos, size, capacity, expected in (
                ('negative', first, (-1, 1, 1), 2, -1),
                ('overflow', first, (2147483647, 2147483647, 1), 2, -1),
                ('edge', (30000000, 200, 0), (1, 1, 1), 2, -1),
                ('before_minimum', (-2147483648, 200, -200), (1, 1, 1), 2, -1),
                ('beyond_ceiling', (1, 319, 1), (1, 2, 1), 4, -1),
                ('short_buffer', first, (2, 1, 1), 3, -1),
                ('missing_chunk', (31, 244, 3), (2, 1, 1), 4, -2)):
            check('batch_read_' + label,
                  read_blocks(pos, size, capacity) == (expected, (-9,) * capacity))
        check('batch_invalid_count', lib.mc_command_blocks_apply(store, None, 0, 0) == -1)
        check('batch_cross_chunk', read_blocks(first, (3, 1, 1), 6) == (3, (0,) * 6))
        sample = row(candidate, state('stone'))
        air = row(first, state('barrel'))
        for label, bad, result in (
                ('stale_state', (air[0], state('stone'), *air[2:]), -3),
                ('invalid_state', (*air[:3], 65536, *air[4:]), -1),
                ('invalid_negative', (*air[:3], -1, *air[4:]), -1),
                ('absent_chunk', (pack((32, 100, 2)), *air[1:]), -2),
                ('outside_world', (pack((3, 320, 1)), *air[1:]), -1),
                ('bad_generation', (*air[:2], -1, *air[3:]), -1),
                ('duplicate_target', sample, -1),
                ('source_not_loaded', (*air[:4], pack((99, 100, 2)), 0), -2),
                ('source_state_changed', (*air[:4], pack(first), 0), -3)):
            check('batch_reject_' + label, apply(sample, bad) == result
                  and read_cell(candidate) == (0, 0) and read_cell(first) == (0, 0))
        check('batch_set_blank_sign', apply(row(third, state('oak_sign'))) == 1)
        check('batch_opaque_entity_clone_rejected', apply(sample, row(first, source=third)) == -7
              and read_cell(candidate) == (0, 0) and read_cell(first) == (0, 0))
        check('batch_opaque_entity_destroy_rejected', apply(row(third, 0), destroy=1) == -7)
        check('batch_replace_blank_sign', apply(row(third, 0)) == 1 and read_cell(third) == (0, 0))
        check('batch_bad_destroy', apply(sample, destroy=2) == -1)
        check('batch_set_and_clone', apply(sample, air, row(second, source=barrel)) == 3)
        check('batch_container_revision', read_cell(first) == (state('barrel'), snapshot(first)[0])
              and snapshot(first)[0] > 0 and get(first, 7)[1] == 0)
        check('batch_cloned_payload', compare(second, barrel) == 1 and get(second, 7) == (stone, 1, opaque))
        check('batch_cloned_generation', snapshot(second)[0] not in (0, snapshot(barrel)[0]))
        check('batch_yzx_order', read_blocks(first, (2, 2, 1), 8) ==
              (4, read_cell(first) + read_cell(second) + read_cell(candidate) + (0, 0)))
        initial = row(third, state('stone'))
        to_remove, from_old = row(second, 0), row(first, source=second)
        put(second, 4, stone, 41)
        check('batch_stale_destination', apply(initial, to_remove) == -3 and read_cell(third) == (0, 0))
        check('batch_stale_source', apply(initial, from_old) == -3 and read_cell(third) == (0, 0))
        check('batch_nonempty_destroy', apply(initial, row(second, 0), destroy=1) == -5
              and get(second, 4) == (stone, 41, b'') and read_cell(third) == (0, 0))
        check('batch_nonempty_same_state_preserved', apply(row(second, state('barrel'))) == 1
              and get(second, 4) == (stone, 41, b''))
        put(first, 3, potion, 1, healing)
        check('batch_overlapping_move', apply(row(second, source=first), row(third, source=second),
                                               row(first, 0)) == 3)
        check('batch_overlapping_source_not_clobbered', read_cell(first) == (0, 0)
              and get(second, 3) == (potion, 1, healing) and get(second, 4)[1] == 0
              and get(third, 4) == (stone, 41, b'') and get(third, 7) == (stone, 1, opaque))
        check('batch_replaced_incarnation', apply(to_remove) == -3)
        check('batch_noop_copy', apply(row(third, source=third)) == 1)
        check('batch_rewrite_type', apply(row(second, source=chest)) == 1
              and compare(second, chest) == 1 and get(second, 20) == (stone, 1, opaque))
        check('batch_overwrite_and_restore', apply(row(first, state('chest'))) == 1
              and get(first, 2) == (b'', 0, b'') and apply(row(first, 0), destroy=1) == 1
              and read_cell(first) == (0, 0))
        from template_fixture import container_payload, opaque_stack_payload

        def record(index, raw):
            return struct.pack('>II', index, len(raw)) + raw

        def template(rows, data, size=None):
            flat = (ct.c_int64 * (len(rows) * 6))(*(n for values in rows for n in values))
            buf = (ct.c_ubyte * len(data)).from_buffer_copy(data)
            return lib.mc_command_templates_apply(store, flat, len(rows), buf,
                                                  len(data) if size is None else size)

        t_left, t_right = (15, 249, 7), (16, 249, 7)
        initial = [row(pos, state('barrel')) for pos in (t_left, t_right)]
        raw = container_payload()
        first_entity, second_entity = record(0, raw), record(1, raw)
        for label, data in (
                ('zero', b''), ('short', b'\x00'), ('out_of_bounds', record(2, raw)),
                ('truncated', first_entity + second_entity[:-1]),
                ('duplicate', first_entity + first_entity),
                ('order', second_entity + first_entity),
                ('oversized', struct.pack('>II', 1, 0xffffffff)),
                ('bad_nbt', record(1, b'\x0a\x00\x00\x01\x00\x07')),
                ('trailing', record(1, raw + b'x')),
                ('bad_id', first_entity + record(1, container_payload(kind='chest'))),
                ('loot_table', first_entity + record(1, container_payload(loot=True))),
                ('bad_slot', first_entity + record(1, container_payload(slot=27))),
                ('bad_count', first_entity + record(1, container_payload(count=65))),
                ('duplicate_slots', first_entity + record(1, container_payload(duplicate=True)))):
            code = template(initial, data)
            check('template_reject_' + label, code == -8 and read_cell(t_left) == (0, 0)
                  and read_cell(t_right) == (0, 0))
        check('template_reject_capacity', template(initial, first_entity, 4194305) == -8)
        check('template_reject_plain_block',
              template([initial[0], row(t_right, state('stone'))], first_entity + second_entity) == -8)
        check('template_reject_copy_source',
              template([initial[0], row(t_right, source=barrel)], first_entity + second_entity) == -8)
        check('template_reject_brewing_slot',
              template([initial[0], row(t_right, state('brewing_stand'))],
                       first_entity + record(1, container_payload(kind='brewing_stand'))) == -8
              and read_cell(t_left) == (0, 0))
        check('template_cross_chunk', template(initial, first_entity + second_entity) == 2)
        check('template_data_and_opaque', compare(t_left, t_right) == 1
              and get(t_left, 1)[:2] == (b'minecraft:apple', 4)
              and get(t_right, 3) == (stone, 2, opaque_stack_payload()))
        old = row(t_right, state('barrel'))
        put(t_right, 4, stone, 2)
        check('template_reject_changed_inventory',
              template([row(t_left, state('stone')), old], second_entity) == -3
              and get(t_right, 4)[1] == 2 and get(t_left, 1)[1] == 4)
        check('template_replace_unchanged_state',
              template([row(t_right, state('barrel'))], record(0, container_payload(count=8))) == 1
              and get(t_right, 4)[1] == 0 and get(t_right, 1)[1] == 8)
        check('save', lib.mc_world_save_all(store, os.fsencode(region), 2, None) == 0)
        lib.mc_store_destroy(store)
        store = None
        store = load()
        check('payload_batch_reload', get(packaged, 1) == (potion, 1, healing)
              and get(packaged, 3) == (potion, 1, water) and get(packaged, 4) == (stone, 6, b'')
              and get(packaged, 26) == (potion, 1, healing))
        check('template_reload', get(t_left, 1)[:2] == (b'minecraft:apple', 4)
              and get(t_right, 1)[:2] == (b'minecraft:apple', 8)
              and get(t_right, 3) == (stone, 2, opaque_stack_payload()))
        check('batch_reload_states', read_cell(candidate) == (state('stone'), 0)
              and read_cell(first) == (0, 0) and read_cell(second)[0] == state('chest'))
        check('batch_reload_containers', compare(second, chest) == 1
              and get(third, 4) == (stone, 41, b'') and get(third, 7) == (stone, 1, opaque))
        check('batch_cold_clone', apply(row(first, source=barrel)) == 1
              and compare(first, barrel) == 1 and get(first, 7) == (stone, 1, opaque))
        check('compare_after_reload', compare(left, right) == 1)
        put(right, 2, potion, 1, water)
        check('compare_difference_after_reload', compare(left, right) == -1)
        check('reload_payloads', get(chest, 2) == (potion, 1, healing)
              and get(chest, 8) == (potion, 1, water) and get(chest, 14) == (stone, 17, b''))
        check('reload_fuel', get(brew, 4) == (b'minecraft:blaze_powder', 5, b''))
        check('reload_single_slot_copies', get(barrel, 1) == (potion, 1, healing)
              and get(barrel, 2)[1] == 0 and get(barrel, 3) == (potion, 1, water)
              and get(chest, 20) == get(barrel, 7) == (stone, 1, opaque))
    finally:
        if store:
            lib.mc_store_destroy(store)
    print(f'[container-command] PASS {total}/{total}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dll', type=Path, default=DEFAULT_DLL)
    parser.add_argument('--region', type=Path, default=find_region())
    args = parser.parse_args()
    if not args.region or not args.region.is_dir():
        parser.error('a fixture region is required')
    with TemporaryDirectory(prefix='container-command-') as tmp:
        dst = Path(tmp) / 'region'
        shutil.copytree(args.region, dst)
        run(bind(args.dll), dst)


if __name__ == '__main__':
    main()
