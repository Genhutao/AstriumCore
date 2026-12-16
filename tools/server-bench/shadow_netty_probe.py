"""Verify an intermediary Netty tree in a plain JVM and optionally inside the strict limited host."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

from heavy_join_probe import write_deps_cp

ROOT = Path(__file__).resolve().parents[2]
PROBE = 'nettyprobe.ShadowNettyProbe'


def run_host(args, wd, tree):
    from limited_host import LimitedHost

    mods = wd / 'mods'
    mods.mkdir()
    with ZipFile(mods / 'netty-probe.jar', 'w') as jar:
        for f in sorted((wd / 'nettyprobe').glob('*.class')):
            jar.write(f, f.relative_to(wd).as_posix())
        jar.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'netty-probe',
                     'version': '1.0.0', 'entrypoints': {'main': [PROBE + '::check']}}))
    env = {k: v for k, v in os.environ.items() if k.upper() in (
        'SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR', 'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS',
        'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1', MCCHAJIAN_SHADOW_CLASSES=str(tree), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(tree),
               TEMP=str(wd), TMP=str(wd), USERPROFILE=str(wd), APPDATA=str(wd), LOCALAPPDATA=str(wd))
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    classes = os.pathsep.join([str(args.classes.resolve(strict=True)), str(ROOT / 'java/demo/build/classes')])
    cmd = [str(args.host.resolve(strict=True)), '40', '--fast', '--no-probe', '--classes', classes,
           '--mods', str(mods), '--mc-version', '1.21.11']
    log = wd / 'host.log'
    with log.open('wb') as out, LimitedHost(cmd, cwd=wd, env=env, stdout=out, stderr=subprocess.STDOUT,
                                           memory=1024, cores=4) as host:
        host.wait(timeout=120)
    text = log.read_text(encoding='utf8', errors='replace')
    for line in text.splitlines():
        if line.startswith(('[shadow-netty]', '[mod] FAILED', '[mod] summary')):
            print(line[:1200])
    if (host.returncode or 'G1-OK' not in text or '[mod] compat-stub' in text or '[mod] FAILED' in text
            or '[mod] init id=netty-probe ' not in text or '[shadow-netty] PASS' not in text):
        raise SystemExit(f'failed: {log}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('shadow', type=Path)
    parser.add_argument('host', type=Path, nargs='?')
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--named-shadow', type=Path)
    args = parser.parse_args()
    tree = args.shadow.resolve(strict=True)
    wd = Path(tempfile.mkdtemp(prefix='netty-probe-', dir=ROOT / 'build'))
    print(wd, flush=True)
    write_deps_cp(wd)
    cp = os.pathsep.join([str(wd), str(tree), (wd / 'tools/codegen/deps-cp.txt').read_text(encoding='utf8')])
    src = ROOT / 'tools/codegen/gen-nms/test/netty/ShadowNettyProbe.java'
    subprocess.run([os.environ.get('JAVAC', 'javac'), '-J-Duser.language=en', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                    '-cp', cp, '-d', wd, src], check=True)
    subprocess.run([os.environ.get('JAVA', 'java'), '-Xverify:all', '-cp', cp, PROBE], cwd=wd, check=True)
    if args.host:
        run_host(args, wd, tree)


if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from error
