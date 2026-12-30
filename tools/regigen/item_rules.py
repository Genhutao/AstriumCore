"""Read the Paper 1.21.11 server's fuel and crafting remainders in a private JVM."""
import os
from pathlib import Path
import subprocess
import tempfile


def inspect_items(server, tags):
    server = Path(server).resolve()
    jar = server / 'versions/1.21.11/paper-1.21.11.jar'
    if not jar.is_file() or not (server / 'libraries').is_dir():
        raise ValueError(f'Expected a mapped Paper server with libraries in {server}')
    with tempfile.TemporaryDirectory(prefix='paper-items-') as work:
        work = Path(work)
        cp = os.pathsep.join(map(str, [work, jar, *sorted((server / 'libraries').rglob('*.jar'))]))
        (work / 'cp.args').write_text('-classpath "' + cp.replace('\\', '/') + '"\n', encoding='utf8')
        (work / 'tags.tsv').write_text(''.join('\t'.join([key, *names]) + '\n'
                                              for key, names in sorted(tags.items())), encoding='utf8')
        source = Path(__file__).resolve().with_name('ItemRulesProbe.java')
        subprocess.run(['javac', '-J-XX:ActiveProcessorCount=2', '--release', '21', '-encoding', 'UTF-8',
                        '-proc:none', '@cp.args', '-d', '.', str(source)], cwd=work, check=True)
        subprocess.run(['java', '-XX:ActiveProcessorCount=2', '-Xmx640m', '@cp.args',
                        'ItemRulesProbe', 'tags.tsv', 'items.tsv'], cwd=work, check=True)
        rows = []
        for line in (work / 'items.tsv').read_text('utf8').splitlines():
            index, name, duration, remainder = line.split('\t')
            rows.append((int(index), name, int(duration), remainder))
        return rows
