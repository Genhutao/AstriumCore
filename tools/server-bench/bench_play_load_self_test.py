"""Validate the high-fanout load driver's batch counters against individual packets."""
import struct
import zlib

from bench_play_load import Player, movement_receipts, worst_tick
from functional_probe import vi


def stream(threshold):
    def frame(body):
        if threshold is not None:
            body = (vi(len(body)) + zlib.compress(body) if len(body) >= threshold
                    else b'\0' + body)
        return vi(len(body)) + body

    # Newlines, bytes that look like a frame header, and IDs with multi-byte VarInts.
    body = b'\n\x0a\x00\x33\xff\x01\x00'
    burst = [frame(b'\x33' + vi(128) + body)] * 7
    burst += [frame(b'\x34' + vi(2) + body + b'\x00\xff'), frame(b'\x36\2\1\2\1'),
              frame(b'\x51\1\0'), frame(b'\x5c' + vi(2) + vi(4))]
    burst += [frame(b'\x51' + vi(511) + b'\n')] * 13
    burst += [frame(b'\x2b' + struct.pack('>q', 42)), frame(b'\x10' + body * 29)]
    return b''.join(burst)


def feed(data, threshold, split, bulk):
    bot = Player(0, 2, None)
    bot.state = 'play'
    bot.threshold = threshold
    sent = []
    bot.send = lambda *args: sent.append(args)
    if not bulk:
        bot.frame_batch = None
    tail = bot.consume_buffer(data[:split])
    tail = bot.consume_buffer(tail + data[split:])
    return (bot.down_bytes, bot.play_packets, bot.relative_packets, bot.centers,
            bot.keepalives, bot.has_tree, sent, tail)


def run():
    checks = 0
    for threshold in (None, 0, 5, 11, 256):
        data = stream(threshold)
        reference = feed(data, threshold, 0, False)
        assert reference[:6] == (len(data), 26, 23, [(2, 4)], 1, True), reference
        assert reference[6] and not reference[7]
        for split in range(len(data) + 1):
            assert feed(data, threshold, split, True) == reference, (threshold, split)
            checks += 1
        # A partial next frame must stay unread without being counted.
        for suffix in (b'\x80', b'\x09\x00\x33\x01', b'\x81\x01\0'):
            assert feed(data + suffix, threshold, 1, True) == reference[:-1] + (suffix,)
    assert worst_tick([{'ms': [1, 56]}, {'ms': [8, 7]}], 'ms', 2) == [8, 56]
    good = 'move packets=21 accepted=21 rejected=0 cancelled=0\n'
    assert movement_receipts(good * 4, 4, 21) == {'clients': 4, 'accepted': 84}
    for bad in (good, good * 5, (good * 4).replace('accepted=21', 'accepted=20', 1)):
        try:
            movement_receipts(bad, 4, 21)
        except AssertionError:
            continue
        raise AssertionError('missed a missing, extra or rejected move')
    print('PASS', checks, 'TCP splits, threshold changes, control frames and strict counters')


if __name__ == '__main__':
    run()
