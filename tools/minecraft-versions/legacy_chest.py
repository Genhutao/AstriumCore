"""Use a shared 27-cell menu in a real mixed-protocol creative room and replay it in lockstep."""
import time

from preview_chest import click, menu
from release_chunks import require
from release_containers import read_open

# Clientbound Open Screen and serverbound Click / Close from the pinned
# packet tables. Menu contents use the existing build packet profile.
LAYOUT = {
    756: (0x2e, 0x08, 0x09), 757: (0x2e, 0x08, 0x09), 758: (0x2e, 0x08, 0x09),
    759: (0x2b, 0x0a, 0x0b), 760: (0x2d, 0x0b, 0x0c), 761: (0x2c, 0x0a, 0x0b),
    762: (0x30, 0x0b, 0x0c), 763: (0x30, 0x0b, 0x0c), 764: (0x31, 0x0d, 0x0e),
    765: (0x31, 0x0d, 0x0e), 766: (0x33, 0x0e, 0x0f), 767: (0x33, 0x0e, 0x0f),
    768: (0x35, 0x10, 0x11), 769: (0x35, 0x10, 0x11), 770: (0x34, 0x10, 0x11),
    771: (0x34, 0x11, 0x12), 772: (0x34, 0x11, 0x12), 773: (0x39, 0x11, 0x12),
    774: (0x39, 0x11, 0x12), 775: (0x3b, 0x12, 0x13), 776: (0x3b, 0x12, 0x13),
    777: (0x3c, 0x12, 0x13), 778: (0x3d, 0x12, 0x13),
}
UNAVAILABLE = 'Shared chests require Minecraft 1.17.1 or newer.'


class View:
    def __init__(self, actor):
        self.actor = actor
        self.protocol = actor.profile.protocol
        self.open_id, self.click_id, self.close_id = LAYOUT[self.protocol]
        self.state = 0
        self.original = actor.items.copy()
        require(self.original[0] and not self.original[8], 'expected one free hotbar slot')
        actor.command('chest')
        require(read_open(actor.take(self.open_id), self.protocol) == 1, 'bad shared Open Screen')
        self.contents({}, 'open')

    def contents(self, top, action, *, carried=None):
        self.state += 1
        wire = self.actor.wire
        original = getattr(wire, 'deadline', None)
        if original is not None:
            wire.deadline = min(original, time.monotonic() + 8)
        try:
            actual = menu(self.actor.take(self.actor.layout.menu), self.protocol)
        finally:
            if original is not None:
                wire.deadline = original
        bag = self.actor.items[9:36] + self.actor.items[:9]
        wanted = top | {27 + i: stack for i, stack in enumerate(bag) if stack}
        if carried:
            del wanted[62]
            wanted[63] = carried
        require(actual == (1, self.state, wanted),
                f'{self.protocol} expected {action} #{self.state} {wanted}, got {actual}')
        self.actor.chest.append([action, self.state, sorted(wanted.items())])

    def act(self, cell, mode, button=0, *, stale=False, cursor=None, changed=None):
        packet = click(self.protocol, self.state - int(stale), cell, mode, button, cursor=cursor, changed=changed)
        self.actor.wire.send(self.click_id, packet)

    def close(self):
        require(self.original == self.actor.items, 'did not restore the starting inventory')
        self.actor.wire.send(self.close_id, b'\1')
        self.actor.inventory(self.actor.take(self.actor.layout.menu), None)


def exercise(players, save):
    viewers = []
    for actor in players:
        if actor.profile.protocol not in LAYOUT:
            actor.message('chest', UNAVAILABLE)
            actor.chest.append(['unsupported'])
        else:
            viewers.append(View(actor))
    require(len(viewers) != 1, 'an active chest needs at least two writers')

    def broadcast(actor, label, top):
        actor.contents(top, label)
        for viewer in viewers:
            if viewer is not actor:
                viewer.contents(top, 'observe')

    for i, source in enumerate(viewers):
        target = viewers[(i + 1) % len(viewers)]
        index = (0, 13, 26)[i]
        stack = source.actor.items[0]
        occupied = {index: stack}
        source.act(index, 2, changed={index: stack, 54: None})
        source.actor.items[0] = None
        broadcast(source, 'deposit', occupied)
        save(i, 'deposit', occupied)
        target.act(index, 1, stale=True)
        target.contents(occupied, 'stale')
        # Some returning actors already hold this variant in the main pack.
        # A number-key swap targets the empty slot without a quick-move merge.
        target.act(index, 2, 8, changed={index: None, 62: stack})
        target.actor.items[8] = stack
        broadcast(target, 'withdraw', {})
        claimed = save(i, 'withdraw', {})
        target.act(62, 0, cursor=stack, changed={62: None})
        target.contents({}, 'cursor', carried=stack)
        require(save(i, 'cursor', {}) == claimed, 'an uncommitted selection changed the disk')
        target.act(index, 0, changed={index: stack})
        target.actor.items[8] = None
        broadcast(target, 'return', occupied)
        source.act(index, 2)
        source.actor.items[0] = stack
        broadcast(source, 'restore', {})
    for viewer in viewers:
        viewer.close()
