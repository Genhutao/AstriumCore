"""Reconstruct player tracking while observers cross chunk edges on protocol 774."""
from __future__ import annotations

from collections import Counter
from dataclasses import dataclass
import json
import math
import struct
import time

import functional_probe as fp
from command_probe import wait_until
from mob_probe import parse_remove
from nether_portal_checks import tp
from paper_probe_host import arguments, command, server, stage

ADMIN = 'TrackWitness'
SCALE = 4096


def quantize(x):
    return math.floor(x * SCALE + .5)


def degrees(angle):
    return math.floor(angle * 256 / 360) & 255


@dataclass
class Replica:
    xyz: tuple[int, int, int]
    yaw: int
    pitch: int
    head: int

    @classmethod
    def expected(cls, pose):
        x, y, z, yaw, pitch = pose
        return cls(tuple(map(quantize, (x, y, z))), degrees(yaw), degrees(pitch), degrees(yaw))


class View:
    def __init__(self, viewer, group):
        self.bot = viewer
        self.expected = {bot.entity_id: bot for bot in group if bot is not viewer}
        self.entities = {}
        self.seen = Counter()
        self.cursor = 0

    def read(self):
        end = len(self.bot.packets)
        for pid, body, _ in self.bot.packets[self.cursor:end]:
            if pid in (0x25, 0x2c, 0x5c):
                self.seen[pid] += 1
                continue
            if pid == 0x4b:
                for wire in parse_remove(body):
                    if wire in self.expected:
                        assert wire in self.entities, ('duplicate removal', self.bot.name, wire)
                        del self.entities[wire]
                        self.seen[pid] += 1
                continue
            if pid not in (0x01, 0x23, 0x33, 0x34, 0x36, 0x51):
                continue
            wire, off = fp.read_vi(body)
            if wire not in self.expected:
                continue
            self.seen[pid] += 1
            if pid == 0x01:
                assert wire not in self.entities, ('duplicate spawn', self.bot.name, wire)
                assert body[off:off+16] == fp.offline_uuid(self.expected[wire].name)
                kind, off = fp.read_vi(body, off + 16)
                assert kind == 155
                x, y, z, speed, pitch, yaw, head, data = struct.unpack('>dddBBBBB', body[off:])
                assert speed == data == 0
                self.entities[wire] = Replica(tuple(map(quantize, (x, y, z))), yaw, pitch, head)
                continue
            assert wire in self.entities, ('movement outside pairing', self.bot.name, wire, hex(pid))
            replica = self.entities[wire]
            if pid == 0x23:
                x, y, z, yaw, pitch, _ = struct.unpack('>ddd24xffB', body[off:])
                replica.xyz = tuple(map(quantize, (x, y, z)))
                replica.yaw, replica.pitch = degrees(yaw), degrees(pitch)
            elif pid == 0x51:
                replica.head, = struct.unpack('>B', body[off:])
            else:
                if pid in (0x33, 0x34):
                    delta = struct.unpack_from('>hhh', body, off)
                    replica.xyz = tuple(a + b for a, b in zip(replica.xyz, delta))
                    off += 6
                if pid in (0x34, 0x36):
                    replica.yaw, replica.pitch = struct.unpack_from('>BB', body, off)
                    off += 2
                assert off + 1 == len(body)
        self.cursor = end

    def differences(self, positions):
        self.read()
        mismatches = []
        for wire, actor in self.expected.items():
            if actor not in positions:
                continue
            pose = positions[actor]
            want = Replica.expected(pose) if pose else None
            got = self.entities.get(wire)
            if want != got:
                mismatches.append((self.bot.name, actor.name, got, want))
        return mismatches


def settle(views, positions, step):
    def mismatches():
        return [item for view in views for item in view.differences(positions)]

    assert wait_until(lambda: not mismatches(), 6), (step, mismatches(), [v.bot.error for v in views])


def update(bot, pose):
    bot.send(0x1e, struct.pack('>dddffB', *pose, 1))


def run(args):
    out = stage(args, 'tracking-stream', ADMIN)
    props = {'view-distance': 5, 'network-compression-threshold': args.compression}
    with server(out, args, 'tracking', ADMIN, properties=props, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
        group = [admin]
        fp.wait_initial_sync(admin)
        for name in ('TrackWest', 'TrackNorth', 'TrackEast'):
            group.append(join(name))
            fp.wait_initial_sync(group[-1])
        for bot in group:
            assert (bot.threshold is not None) == (args.compression >= 0), (bot.name, bot.threshold)
        views = [View(viewer, group) for viewer in group]
        initial = [(9.25, -59., 8.5), (15.875, -59., 2.5), (5.5, -59., .125), (12.25, -59., 4.5)]
        for bot, coords in zip(group, initial):
            tp(admin, bot, coords, ADMIN)
        target = {bot: (*pt, 0., 0.) for bot, pt in zip(group, initial)}
        for bot, pose in target.items():
            update(bot, pose)
        settle(views, target, 'setup')
        baseline = [v.seen.copy() for v in views]
        # Cross two independent boundaries. One player stays in a fixed chunk
        # and moves continuously so a missed delta is not masked by a new Add.
        for step in range(1, args.steps + 1):
            sign = -1 if step % 2 else 1
            yaw = float((step * 11) % 360 - 180)
            pitch = float(step % 69 - 35)
            target[group[1]] = (16 - sign * .125, -59., 2.5, yaw, pitch)
            target[group[2]] = (5.5, -59., sign * .125, -yaw, pitch)
            target[group[3]] = (12.25 + min(step % 32, 32 - step % 32) * .125, -59.,
                                4.5 + sign * .0625, 0., 0.)
            target[admin] = (*initial[0], -yaw, -pitch)
            for bot in (group[3], admin, group[1], group[2]):
                update(bot, target[bot])
            if step % 8 == 0 or step == args.steps:
                settle(views, target, step)
            time.sleep(.043)
        for bot in group:
            command(bot, '/list', ADMIN)
        settle(views, target, 'drained')
        counts = []
        for index, view in enumerate(views):
            delta = view.seen - baseline[index]
            assert not delta[1] and not delta[0x4b], ('lost pairing', view.bot.name, delta)
            assert delta[0x34] and delta[0x51], ('no relative rotation', view.bot.name, delta)
            if index in (1, 2):
                assert delta[0x25] and delta[0x2c] and delta[0x5c], ('no view change', view.bot.name, delta)
                assert delta[0x33] and delta[0x36], ('missing movement or look', view.bot.name, delta)
            counts.append({hex(k): v for k, v in sorted(delta.items())})
        # A visible departure and subsequent re-entry must reset the baseline.
        actor = group[-1]
        tp(admin, actor, (106.5, -59., 4.5), ADMIN)
        settle(views[:-1], {actor: None}, 'out of range')
        tp(admin, actor, initial[-1], ADMIN)
        target[actor] = (*initial[-1], -89., 20.)
        update(actor, target[actor])
        settle(views, target, 'back in range')
        for index, view in enumerate(views[:-1]):
            delta = view.seen - baseline[index]
            assert delta[0x01] == delta[0x4b] == 1, ('unpaired re-entry', view.bot.name, delta)
        target[actor] = (12.125, -59., 4.75, 40., 30.)
        update(actor, target[actor])
        settle(views, target, 'after re-entry')
        report = {'steps': args.steps, 'compression': args.compression, 'packets_by_viewer': counts}
        (out / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
        print('PASS', report, flush=True)


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--steps', type=int, default=80)
    parser.add_argument('--compression', type=int, default=256)
    run(parser.parse_args())
