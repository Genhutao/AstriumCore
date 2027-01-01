"""Validate the inventory JNI codec and compare snapshot polling with the former accessors."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = Path(__file__).resolve().parent / "inventory-bench"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--demo', type=Path, default=ROOT / 'java/demo/build/classes')
    parser.add_argument('--jdk', type=Path)
    parser.add_argument('--compiler', default='cl' if os.name == 'nt' else 'c++')
    args = parser.parse_args()
    jdk = args.jdk.resolve() if args.jdk else Path(shutil.which('javac')).resolve().parents[1]
    os_name = 'win32' if os.name == 'nt' else 'darwin' if sys.platform == 'darwin' else 'linux'
    net = ROOT / 'native/src/net'
    paths = [net, ROOT / 'native/include', ROOT / 'native/src/bridge',
             jdk / 'include', jdk / 'include' / os_name]
    sources = [str(SOURCE / 'inventory_wire.cpp'), str(net / 'buffer.cpp'), str(net / 'varint.cpp')]
    dependencies = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf8').strip().strip('"')
    with tempfile.TemporaryDirectory(prefix='astrium-jni-') as folder:
        work = Path(folder).resolve()
        cp = os.pathsep.join((str(work), str(args.classes.resolve()), str(args.demo.resolve()), dependencies))
        dll = work / ('inventory_wire.dll' if os.name == 'nt' else 'libinventory_wire.so')
        if Path(args.compiler).stem.lower() in ('cl', 'clang-cl'):
            cmd = [args.compiler, '/nologo', '/std:c++20', '/O2', '/EHsc', '/utf-8', '/W4', '/WX',
                   '/DNOMINMAX', '/LD', '/MD', *('/I' + str(p) for p in paths), *sources, '/Fe' + str(dll)]
        else:
            cmd = [args.compiler, '-std=c++20', '-O2', '-shared', '-fPIC',
                   *('-I' + str(p) for p in paths), *sources, '-o', str(dll)]
        subprocess.run(cmd, cwd=work, check=True, timeout=180)
        subprocess.run([str(jdk / 'bin/javac'), '-proc:none', '--release', '21', '-encoding', 'UTF-8',
                        '-cp', cp, '-d', str(work), str(SOURCE / 'InventoryWireBench.java')],
                       cwd=work, check=True, timeout=120)
        subprocess.run([str(jdk / 'bin/java'), '-XX:ActiveProcessorCount=2', '-Xms128m', '-Xmx512m',
                        '-cp', cp, 'com.mcchajian.rt.inventory.InventoryWireBench', str(dll)],
                       cwd=work, check=True, timeout=300)


if __name__ == '__main__':
    main()
