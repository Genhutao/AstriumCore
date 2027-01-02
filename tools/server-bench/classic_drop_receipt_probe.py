#!/usr/bin/env python3
"""Classic inventory drop confirmations must describe the actual committed debit."""
import argparse
from contextlib import ExitStack
import os
from pathlib import Path
import struct
import subprocess
import time

from box_compat_probe import Traveller
from merchant_compat_probe import (CLASSIC, LOOPBACK, Payload, environment, free_ports, item_id, offline_id,
                                   require, write_json)


class DropPlayer(Traveller):
    def read_item(self, data):
        row = super().read_item(data)
        if not row or row[0] != item_id('STONE'):
            return row
        encoded = Payload(row[1])
        require(encoded.unpack('>B')[0] == 1, 'missing stone')
        encoded.varint()
        count, tag = encoded.unpack('>bB')
        encoded.finish()
        require(0 < count <= 64 and not tag, 'unexpected stone stack')
        return row[0], count

    def expect(self, amount):
        return self.slots[36] == ((item_id('STONE'), amount) if amount else None) and self.cursor is None

    def throw(self, index, button, accepted, remaining):
        self.transaction += 1
        serial = self.transaction
        # The result of the old THROW operation is an empty carried stack.
        self.send('CONTAINER_CLICK', struct.pack('>BhBHB?', 0, index, button, serial, 4, False))
        self.wait(lambda: len(self.receipts) >= serial, f'confirmation {serial}')
        require(self.receipts[-1] == (0, serial, accepted), f'wrong drop receipt {self.receipts}')
        require(self.expect(remaining), f'inventory before ack {self.slots}')


def run(args):
    root = args.out
    root.mkdir(parents=True, exist_ok=False)
    port = free_ports()[0]
    releases = [(p, name, 'Drop' + name.replace('.', '_')) for p, versions in CLASSIC.items() for name in versions]
    write_json(root / 'ops.json', [dict(name=u, uuid=str(offline_id(u)), level=4, bypassesPlayerLimit=False)
                                   for _, _, u in releases])
    settings = ['server-ip=' + LOOPBACK, f'server-port={port}', 'online-mode=false', 'gamemode=survival',
                'network-compression-threshold=256', 'view-distance=2', 'difficulty=peaceful',
                'spawn-protection=0', 'level-name=world', 'pause-when-empty-seconds=-1']
    (root / 'server.properties').write_text('\n'.join(settings) + '\n', encoding='utf8')
    cp = os.pathsep.join((str(args.classes), str(args.demo), args.deps_cp.read_text('utf-8-sig').strip()))
    cmd = [str(args.host), '40', '--fast', '--no-probe', '--classes', cp, '--bind-ip', LOOPBACK,
           '--net-port', str(port), '--max-players', '8', '--store-area', '2', '--hold-seconds', '240',
           '--new-world-754', str(root / 'world')]
    for p in CLASSIC:
        cmd += [f'--compat-{p}', str(args.tables / f'native{p}-tables')]
    env = environment(args.java)
    env['MCCHAJIAN_OPS_JSON'] = str(root / 'ops.json')
    log = root / 'host.log'
    with log.open('xb') as stream:
        host = subprocess.Popen(cmd, cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT)
    report = {}
    try:
        for _ in range(1600):
            require(host.poll() is None, f'host startup failed: {log}')
            if b'holding for' in log.read_bytes():
                break
            time.sleep(.05)
        else:
            raise TimeoutError(log)
        for i, (p, release, user) in enumerate(releases):
            with ExitStack() as stack:
                player = DropPlayer(args, root, stack, port, release, p, user)
                # Move the next player clear of the previous player's drops.
                player.command(f'tp {user} {4 + 12 * i} 80 4', 'Teleported')
                player.command('gamemode survival ' + user)
                player.command('clear ' + user)
                player.command(f'give {user} stone 4')
                player.wait(lambda: player.expect(4), 'starting hotbar')
                player.throw(37, 0, False, 4)
                player.throw(36, 0, True, 3)
                player.throw(36, 1, True, 0)
                player.throw(36, 1, False, 0)
                player.command('list', user)
                report[release] = player.receipts
                print('PASS', release, player.receipts, flush=True)
                if i == len(releases) - 1:
                    player.command('stop')
                    require(host.wait(timeout=40) == 0, 'unclean shutdown')
        write_json(root / 'report.json', report)
    finally:
        if host.poll() is None:
            host.terminate()
            host.wait(timeout=20)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('host', 'java', 'classes', 'demo', 'deps-cp', 'tables', 'out'):
        parser.add_argument('--' + key, type=lambda path: Path(path).resolve(), required=True)
    run(parser.parse_args())
