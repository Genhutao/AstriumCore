"""Compile an intermediary mod and test value/codec semantics inside the strict limited host."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from heavy_join_probe import write_deps_cp
from limited_host import LimitedHost

ROOT = Path(__file__).resolve().parents[2]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('shadow', type=Path)
    p.add_argument('host', type=Path)
    p.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    p.add_argument('--named-shadow', type=Path)
    args = p.parse_args()
    shadow = args.shadow.resolve(strict=True)
    classes = args.classes.resolve(strict=True)
    wd = Path(tempfile.mkdtemp(prefix='values-', dir=ROOT / 'build'))
    print(wd, flush=True)
    write_deps_cp(wd)
    cp = (wd / 'tools/codegen/deps-cp.txt').read_text(encoding='utf8')
    src = ROOT / 'tools/codegen/gen-nms/test/values/ShadowValuesProbe.java'
    subprocess.run(['javac', '-J-Duser.language=en', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                    '-cp', os.pathsep.join([str(shadow), cp]), '-d', str(wd), str(src)], check=True)
    mods = wd / 'mods'
    mods.mkdir()
    with zipfile.ZipFile(mods / 'values-probe.jar', 'w') as z:
        for f in sorted((wd / 'valuesprobe').glob('*.class')):
            z.write(f, f.relative_to(wd).as_posix())
        z.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'values-probe', 'version': '1.0.0',
                   'entrypoints': {'main': ['valuesprobe.ShadowValuesProbe::check']}}))
    env = {k: v for k, v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR',
           'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1', MCCHAJIAN_SHADOW_CLASSES=str(shadow), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(shadow),
               TEMP=str(wd), TMP=str(wd), USERPROFILE=str(wd), APPDATA=str(wd), LOCALAPPDATA=str(wd))
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    cmd = [str(args.host.resolve(strict=True)), '40', '--fast', '--no-probe', '--classes',
           os.pathsep.join([str(classes), str(ROOT / 'java/demo/build/classes')]),
           '--mods', str(mods), '--mc-version', '1.21.11']
    log = wd / 'host.log'
    with log.open('wb') as out, LimitedHost(cmd, cwd=wd, env=env, stdout=out, stderr=subprocess.STDOUT,
                                            memory=1024, cores=4) as host:
        host.wait(timeout=120)
    text = log.read_text(encoding='utf8', errors='replace')
    for line in text.splitlines():
        if line.startswith(('[shadow-values]', '[mod] FAILED')):
            print(line[:1100], flush=True)
    if (host.returncode or 'G1-OK' not in text or '[mod] compat-stub' in text or '[mod] FAILED' in text
            or '[mod] init id=values-probe ' not in text or '[shadow-values] PASS' not in text):
        raise SystemExit(f'failed: {log}')


if __name__ == '__main__':
    main()
