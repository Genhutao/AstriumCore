"""Native capacity and merge checks for ITEMDROP v4. Uses a fresh process; no world store needed."""
import argparse
import ctypes as c
import hashlib
import json
from pathlib import Path


def main():
    if not __debug__:
        raise RuntimeError('Assertions required')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge', type=Path)
    parser.add_argument('--out', type=Path)
    args = parser.parse_args()
    dll = c.CDLL(str(args.bridge.resolve(strict=True)))
    P, I, U = c.c_void_p, c.c_int, c.c_uint32
    def fn(name, ret, *types):
        f = getattr(dll, 'mc_' + name)
        f.restype, f.argtypes = ret, types
        return f
    pool = fn('entity_pool', P)()
    capacity = fn('itemdrop_capacity', U)()
    spawn = fn('itemdrop_spawn', I, P, c.c_double, c.c_double, c.c_double, I, I)
    tick = fn('itemdrop_tick', I, P, c.c_double)
    active = fn('itemdrop_active_count', I)
    view_at = fn('itemdrop_view_at', I, I, P)
    set_nbt = fn('itemdrop_set_nbt', I, I, c.c_void_p, I)
    get_nbt = fn('itemdrop_nbt', I, I, c.POINTER(c.c_void_p))
    dump = fn('itemdrop_dump', I, c.c_char_p, I)
    active_slots = fn('itemdrop_active_slots', U, c.POINTER(c.c_int32), U)
    despawn = fn('itemdrop_despawn', I, I)
    assert pool is not None and capacity == 4096, capacity
    # 1) 200 single items at the same point -> 4 slots (64,64,64,8), including slots >127.
    for _ in range(200):
        assert spawn(None, 10.0, 120.0, 10.0, 1, 1) >= 0
    assert active() == 200
    for _ in range(5):
        assert tick(None, 0.05) >= 0
    assert active() == 4, active()
    # 2) Fill 128 distant slots with item 2, then place three partial item-1 stacks at slots 128..130.
    for i in range(128):
        assert spawn(None, 40.0 + (i % 8), 120.0, 40.0 + (i // 8) * 2.0, 2, 64) >= 0
    base = active()
    assert base == 132, base
    assert spawn(None, 20.0, 120.0, 20.0, 1, 40) >= 0
    assert spawn(None, 20.15, 120.0, 20.0, 1, 30) >= 0
    assert spawn(None, 20.3, 120.0, 20.0, 1, 20) >= 0
    for _ in range(5):
        assert tick(None, 0.05) >= 0
    after = active()
    assert after == base + 2, (after, base)  # 40+20 merge, 30 stays
    buf = c.create_string_buffer(65536)
    n = dump(buf, len(buf))
    assert n > 0
    text = buf.value.decode('utf8')
    counts = [int(part.split('count=')[1].split()[0]) for part in text.splitlines()]
    assert counts.count(60) == 1 and counts.count(30) == 1 and counts.count(40) == 0, counts[-5:]
    # 3) NBT/component patch up to 4096 B accepted; old 128 B and 1024 B limits removed.
    slot = spawn(None, 5.0, 120.0, 5.0, 1, 1)
    assert slot >= 0
    data = bytes((i * 37 + 11) & 255 for i in range(4096))
    raw = c.create_string_buffer(data)
    ptr = c.cast(raw, c.c_void_p)
    assert set_nbt(slot, None, 0) == 0
    assert set_nbt(slot, ptr, 128) == 0
    assert set_nbt(slot, ptr, 1024) == 0
    assert set_nbt(slot, ptr, 4096) == 0
    out = c.c_void_p()
    assert get_nbt(slot, c.byref(out)) == 4096
    assert c.string_at(out.value, 4096) == data
    assert set_nbt(slot, ptr, 4097) == -4
    assert get_nbt(slot, c.byref(out)) == 4096 and c.string_at(out.value, 4096) == data
    # 4) Active bitmap enumeration matches count, is ascending, and drops on despawn.
    slots = (c.c_int32 * 4096)()
    listed = active_slots(slots, 4096)
    assert listed == active(), (listed, active())
    got = [int(slots[i]) for i in range(listed)]
    assert got == sorted(set(got)), 'active slots not strictly ascending'
    assert slot in got
    assert despawn(slot) == 0
    assert active_slots(slots, 4096) == listed - 1
    assert slot not in [int(slots[i]) for i in range(listed - 1)]
    assert active() == listed - 1
    print('PASS active_slots bitmap roundtrip and despawn clear')
    result = dict(bridge_sha256=hashlib.sha256(args.bridge.read_bytes()).hexdigest(), capacity=capacity,
                  merge200_active=4, merge_after_shift=after, counts_tail=counts[-4:], nbt_max=4096,
                  nbt_overflow_code=-4)
    if args.out:
        with args.out.open('x', encoding='utf8') as f:
            json.dump(result, f, indent=2)
    print('PASS capacity=4096 merge200=4 merge>127=2 partial stacks nbt=4096 overflow=-4')


if __name__ == '__main__':
    main()
