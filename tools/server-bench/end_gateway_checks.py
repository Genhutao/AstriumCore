"""Paper-only helpers shared by the End gateway protocol probe."""
from __future__ import annotations

from pathlib import Path

from paper_probe_host import command, compile_plugin


def install(out):
    return compile_plugin(out, Path(__file__).with_name('end-gateway-plugin'), 'EndGatewayProbe')


def _value(value):
    if isinstance(value, bool):
        return str(value).lower()
    if isinstance(value, (tuple, list)):
        return ','.join(map(str, value))
    return str(value)


def paper(admin, operation='stats', **expected):
    reply = command(admin, '/gatewayprobe ' + operation, 'GW ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('GW ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        if row.get(key) != _value(value):
            raise AssertionError(('gateway callback', operation, key, value, row))
    if row['calls'] != row['dedicated']:
        raise AssertionError(('gateway event not delivered to both APIs', operation, row))
    return row


def _block(point):
    if len(point) != 3 or any(v != int(v) for v in point):
        raise ValueError(('gateway block coordinates required', point))
    return ' '.join(str(int(v)) for v in point)


def check_state(admin, source, target, *, generated=True):
    """Exercise defensive snapshots, live writes, stale CAS, PDC and clearing the exit."""
    at, dest = _block(source), _block(target)
    target = tuple(map(int, target))
    rows = {'initial': paper(admin, 'read ' + at, exit=target if generated else '-',
                             exact=generated, age=200 if generated else 0, marker='-')}
    rows['changed'] = paper(admin, f'write {at} -3.125 75.999 29.1 false 491 new',
                            exit=(-4, 75, 29), exact=False, age=491, marker='new')
    rows['live'] = paper(admin, 'live ' + at, exit=(-4, 75, 29), exact=True, age=4294967301, marker='live')
    rows['stale'] = paper(admin, 'stale ' + at, exit=(-4, 75, 29), exact=True, age=734, marker='winner')
    rows['cleared'] = paper(admin, 'clear ' + at, exit='-', exact=False, age=734, marker='-')
    rows['restored'] = paper(admin, f'write {at} {dest} true 733 retained',
                             exit=target, exact=True, age=733, marker='retained')
    return rows


def check_persistence(admin, source, target):
    """Verify a fresh process read the original exit and the edited document."""
    _block(target)
    return paper(admin, 'read ' + _block(source), exit=tuple(map(int, target)), exact=True,
                 age=733, marker='retained')


def check_custom(admin, source, target, *, restart):
    """A command-created gateway has no generated exit. Replacing it must retire its entire document."""
    at = _block(source)

    def change(block):
        command(admin, f'/execute in the_end run setblock {at} {block}', 'Changed the block')
        command(admin, f'/execute in the_end if block {at} {block}', 'Test passed')

    if not restart:
        change('end_gateway')
        return check_state(admin, source, target, generated=False)
    result = {'retained': check_persistence(admin, source, target)}
    change('air')
    change('end_gateway')
    result['new'] = paper(admin, 'read ' + at, exit='-', exact=False, age=0, marker='-')
    return result


def run_custom(args):
    """Isolated three-boot supplement to the natural gateway and ender pearl probe."""
    import json

    import functional_probe as fp
    from dragon_battle_probe import chunk_at, goto
    from paper_probe_host import server, stage

    name = 'GatewayAdmin'
    source, target = (103, 83, 4), (108, 74, -7)
    out = stage(args, 'custom-gateway', name)
    install(out)
    result = {}
    for i, label in enumerate(('write', 'reload', 'reset')):
        with server(out, args, label, name, MCCHAJIAN_MOBS_DISABLE='1') as (admin, join):
            fp.wait_initial_sync(admin)
            bot = join('GatewayCaller' + str(i))
            fp.wait_initial_sync(bot)
            mark = len(bot.packets)
            goto(admin, bot, (101.5, 75., 3.5))
            chunk_at(bot, mark, source[0], source[2])
            if i < 2:
                result[label] = check_custom(admin, source, target, restart=i == 1)
            else:
                result[label] = paper(admin, 'read ' + _block(source), exit='-', exact=False, age=0, marker='-')
    path = out / 'result.json'
    path.write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')
    print('PASS', path, flush=True)
    return result


if __name__ == '__main__':
    from paper_probe_host import arguments
    run_custom(arguments(__doc__).parse_args())
