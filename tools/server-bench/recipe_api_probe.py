"""Paper plugin recipe events, join ordering, isolated fake XP and dirty book reload."""
import json
from pathlib import Path
import re
import struct

import functional_probe as fp
from managed_dimension_probe import check
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import profile

ACTOR = 'BookOwner'
PEER = 'BookPeer'


def action(bot, name):
    reply = command(bot, '/bookprobe ' + name, 'BOOK ' + name + ' ok', timeout=25)
    checks = int(check(re.search(rb' ok (\d+)', reply), 'no count', reply)[1])
    check(checks, 'zero checks')
    print('PASS', name, checks, flush=True)
    return checks


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'recipe-api', ACTOR)
    compile_plugin(out, Path(__file__).parent / 'recipe-api-plugin', 'BookProbe')
    with server(out, args, 'write', ACTOR) as (bot, join):
        fp.wait_initial_sync(bot)
        peer = join(PEER)
        fp.wait_initial_sync(peer)
        # A new player also learns the default crafting-table recipe after
        # the initial PLAY packets. Use a command on both connections as a
        # tick barrier before asserting which packets a discovery delivered.
        count = action(peer, 'peer')
        count += action(bot, 'peer')
        begin, other = len(bot.packets), len(peer.packets)
        count += action(bot, 'grant')
        count += action(peer, 'peer')
        packets = bot.packets[begin:]
        adds = [body for pid, body, _ in packets if pid == 0x48 and body[-1] == 0]
        check(len(adds) == 1 and adds[0][0] == 1 and fp.read_vi(adds[0], 1)[0] == 771
              and adds[0][-2:] == b'\x02\x00', 'notification flags or duplicate add', adds)
        fake = [struct.pack('>f', .625) + b'\xc1\x02\x00', struct.pack('>f', .75) + b'\x00\x00']
        check([body for pid, body, _ in packets if pid == 0x65] == fake, 'wrong XP packet')
        leaked = [(pid, body[:12]) for pid, body, _ in peer.packets[other:]
                  if pid == 0x65 or pid == 0x48 and body[-1] == 0]
        check(not leaked, 'leaked to peer', leaked)
        command(bot, '/recipe give BookOwner minecraft:map', 'No new recipes were learned')
        start = len(bot.packets)
        count += action(bot, 'take')
        check([body for pid, body, _ in bot.packets[start:] if pid == 0x49] == [b'\x01\x83\x06'], 'bad REMOVE')
        count += action(bot, 'save')
        known = profile(out, ACTOR)['recipeBook']['recipes']
        check('minecraft:melon' in known and 'minecraft:yellow_terracotta' in known, 'checkpoint')
    with server(out, args, 'read', ACTOR) as (bot, _):
        fp.wait_initial_sync(bot)
        count += action(bot, 'cold')
    known = profile(out, ACTOR)['recipeBook']['recipes']
    check('minecraft:melon' not in known and 'minecraft:yellow_terracotta' not in known, 'stale recipes')
    result = {'pass': True, 'checks': count}
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', result)


if __name__ == '__main__':
    main()
