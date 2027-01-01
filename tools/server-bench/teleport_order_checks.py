"""Exercise packet-order races at the boundary between plugin teleports and movement."""
from __future__ import annotations

import json
import queue
import struct

import functional_probe as fp
from dimension_probe import parse_sync_pos
from nether_portal_checks import check
from paper_probe_host import arguments, command, server, stage

ADMIN, RUNNER = 'TeleportHost', 'QuickReply'


def run(args):
    point = (-159.5, -59., 3.5)
    for tid in (0, 1, 127, 128, 16383, 16384, 2097151, 2097152, 268435455, 268435456, 2147483647):
        payload = fp.vi(tid) + struct.pack('>ddd24xffI', *point, -90., 55., 0)
        check(parse_sync_pos(payload) == (tid, *point), 'teleport sequence width', tid)
    out = stage(args, 'teleport-order', ADMIN)
    results = []
    with server(out, args, 'teleport', ADMIN, properties={'view-distance': 2},
                MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        fp.wait_initial_sync(admin)
        runner = join(RUNNER)
        fp.wait_initial_sync(runner)
        send = runner.send
        replies = queue.Queue()
        target = None

        def intercept(packet, body=b''):
            if packet != 0:
                return send(packet, body)
            # Reply on the actual reader thread. Waiting for /tp feedback
            # first conceals the order bug on a fast loopback connection.
            if target is not None:
                send(0, body)
                runner.move(*target)
            replies.put(fp.read_vi(body)[0])

        runner.send = intercept

        def teleport(point, step=None):
            nonlocal target
            target = step
            start = len(runner.packets)
            command(admin, '/tp ' + RUNNER + ' ' + ' '.join(map(str, point)), 'Teleported')
            identifier = replies.get(timeout=10)
            frame = runner.wait_packet(lambda p: p[0] == 0x46 and p[2] == identifier, 8, start)
            check(frame and parse_sync_pos(frame[1])[1:] == point,
                  'missing teleport', identifier, point, runner.error)
            return identifier

        def verify(label, point):
            # An ordered barrier on this socket, followed by a second host
            # command, exposes both the connection and next-tick pool state.
            command(runner, '/list', ADMIN)
            expected = '[%sd,%sd,%sd]' % point
            command(admin, '/data get entity ' + RUNNER + ' Pos', expected, 4)
            results.append((label, point))
            print('PASS', label, expected, flush=True)

        a = (6.5, -59., 3.5)
        b = (7.5, -59., 3.5)
        earlier = teleport(a)
        runner.move(1.5, -59., 3.5)
        verify('stale movement before confirm', a)
        latest = teleport(b)
        check(earlier != latest and min(earlier, latest) >= 0x400000, 'reused confirmation', earlier, latest)
        for old in (1, 2, earlier, earlier, latest + 10):
            send(0, fp.vi(old))
            runner.move(8.5, -59., 3.5)
            verify('foreign or repeated confirm ' + str(old), b)
        send(0, fp.vi(latest))
        runner.move(7.5, -59., 6.5)
        verify('step after current confirm', (7.5, -59., 6.5))
        send(0, fp.vi(latest))
        runner.move(8.5, -59., 6.5)
        verify('repeated confirm after release', (8.5, -59., 6.5))
        for i in range(24):
            x = (6.5, 4.5, 15.5, 16.5, -128.5, 128.5)[i % 6]
            point = (x, -59., 3.5)
            target = (x + 1, -59., 6.5)
            teleport(point, target)
            verify('immediate post-confirm movement ' + str(i), target)
        # Idle clients still require a chunk centre transition, even if their
        # next movement packet does not arrive for many ticks.
        start = len(runner.packets)
        point = (-159.5, -59., 3.5)
        current = teleport(point)
        frame = runner.wait_packet(lambda p: p[0] == 0x5c and fp.read_vi(p[1])[0] == (-10 & 0xffffffff),
                                   10, start)
        check(frame, 'missing centre on idle teleport', runner.error)
        verify('stationary client', point)
        send(0, fp.vi(current))
        runner.send = send
    log = (out / 'teleport.log').read_text('utf8', errors='replace')
    check('confirm=' + str(current) + ']' in log, 'new host path missing')
    (out / 'result.json').write_text(json.dumps(results, indent=2) + '\n', encoding='utf8')
    print('PASS', len(results), 'teleport order checks', out, flush=True)


if __name__ == '__main__':
    run(arguments(__doc__).parse_args())
