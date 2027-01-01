"""Paper API observer for real ghast fireballs, reflection and block destruction."""
from pathlib import Path

from paper_probe_host import command, compile_plugin


def install(out):
    return compile_plugin(out, Path(__file__).with_name('ghast-fireball-plugin'), 'GhastFireballProbe')


def paper(admin, operation='stats', **expected):
    reply = command(admin, '/fireprobe ' + operation, 'FB ').decode('utf8', 'replace')
    row = dict(pair.split('=', 1) for pair in reply.split('FB ', 1)[1].split(' end', 1)[0].split())
    expected['errors'] = '-'
    for key, value in expected.items():
        wanted = str(value).lower() if isinstance(value, bool) else str(value)
        if row.get(key) != wanted:
            raise AssertionError(('fireball callback', operation, key, value, row))
    return row
