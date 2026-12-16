"""Install 1.21.11's two real Netty wrappers in a freshly compiled Fabric staging tree.

Run after javac, before publishing the staging directory. The server jar is input
only, never on either classpath. Only the two intermediary class files are replaced.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
BUFFERS = ('net/minecraft/class_2540.class', 'net/minecraft/class_9129.class')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mapping', type=Path, help='merged official/intermediary/named Tiny v2')
    parser.add_argument('server', type=Path, help='unbundled official 1.21.11 server jar')
    parser.add_argument('classes', type=Path, help='disposable intermediary javac output')
    parser.add_argument('--libraries', type=Path, help='server libraries root (ASM, Netty, DFU, etc.)')
    args = parser.parse_args()
    tree = args.classes.resolve(strict=True)
    for name in BUFFERS:
        path = tree / name
        if not path.is_file() or path.resolve() != path:
            parser.error(f'expected regular generated class: {path}')
    with ZipFile(args.server) as jar:
        version = json.loads(jar.read('version.json'))
        if (version['id'], version['protocol_version']) != ('1.21.11', 774):
            parser.error('expected the official 1.21.11 (protocol 774) server')

    libs = args.libraries or Path(os.environ.get('ASTRIUM_MC_LIBRARIES',
                                                args.server.resolve().parents[2] / '_testserver/libraries'))
    groups = ('org/ow2/asm', 'io/netty', 'com/mojang/datafixerupper', 'com/google/code/gson',
              'com/google/guava', 'org/joml', 'it/unimi/dsi/fastutil', 'org/slf4j')
    jars = [str(jar.resolve()) for group in groups for jar in sorted((libs / group).rglob('*.jar'))]
    if not jars:
        parser.error(f'missing server libraries under {libs}; specify --libraries')

    # Keep tool classes and unverified results out of the shadow tree. The JVM
    # resolves all referenced types against the actual Netty and shadow classes.
    with tempfile.TemporaryDirectory(dir=tree.parent, prefix='netty-build-') as tmp:
        stage = Path(tmp)
        source = HERE / 'src/gen_nms'
        subprocess.run([os.environ.get('JAVAC', 'javac'), '--release', '21', '-encoding', 'UTF-8',
                        '-proc:none', '-cp', os.pathsep.join(jars), '-d', tmp,
                        source / 'MappingSet.java', source / 'TinyV2Parser.java',
                        HERE / 'netty-src/NettyBuffers.java'], check=True)
        subprocess.run([os.environ.get('JAVA', 'java'), '-Xverify:all', '-cp',
                        os.pathsep.join([tmp, str(tree), *jars]), 'NettyBuffers',
                        args.mapping, args.server, tmp], check=True)
        for name in BUFFERS:
            (stage / name).replace(tree / name)
    print(f'[netty] installed {len(BUFFERS)} verified classes in {tree}')


if __name__ == '__main__':
    main()
