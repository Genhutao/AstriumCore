"""Decode peer-held item deltas and gestures for both direct preview rooms."""
from play393 import MAX_NBT_TAGS
from release_chunks import require
from release_gameplay import read_stack


def equipment(data, protocol, held):
    updated = held.copy()
    previous = -1
    while True:
        raw = data.read(1)[0]
        slot = raw & 0x7f
        require(previous < slot <= 1 and (protocol >= 735 or raw == slot), 'unknown or repeated hand')
        item = read_stack(data, protocol, [MAX_NBT_TAGS], stone_variants=True)
        require((item is None or item[0] <= 7) and item != held[slot], 'invalid or redundant item')
        updated[slot] = item
        previous = slot
        if not raw & 0x80:
            data.finish()
            return updated


def gesture(data, protocol):
    hand = data.read(1)[0]
    if protocol >= 777:
        require(hand in (0, 1) and data.varint() == 1 and data.varint() == 6, 'wrong whack animation')
    else:
        require(hand in (0, 3), 'unexpected animation')
        hand = int(hand == 3)
    data.finish()
    return hand
