"""Invoke Farmer's Delight's installed factories in a pinned, isolated Fabric host (not a world test)."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from heavy_join_probe import load_rows, prepare_mods, write_deps_cp
from limited_host import LimitedHost

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('shadow', type=Path)
    parser.add_argument('host', type=Path)
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--named-shadow', type=Path)
    args = parser.parse_args()
    shadow = args.shadow.resolve(strict=True)
    classes = args.classes.resolve(strict=True)
    wd = Path(tempfile.mkdtemp(prefix='farmer-offers-', dir=ROOT / 'build'))
    print(wd, flush=True)
    base, rows = load_rows()
    mods, _, jars = prepare_mods(base, rows, 'farmers-delight-refabricated', wd)
    root, = [m for m in jars if m['mod'] == 'farmersdelight']
    print(root, flush=True)
    write_deps_cp(wd)
    cp = (wd / 'tools/codegen/deps-cp.txt').read_text(encoding='utf8')
    src = ROOT / 'tools/codegen/gen-nms/test/values/FarmerOffersProbe.java'
    subprocess.run(['javac', '-J-Duser.language=en', '-encoding', 'UTF-8', '--release', '21', '-proc:none',
                    '-cp', os.pathsep.join([str(shadow), str(mods / root['file']), cp]), '-d', str(wd), str(src)], check=True)
    with zipfile.ZipFile(mods / 'offers-probe.jar', 'w') as z:
        for f in sorted((wd / 'offersprobe').glob('*.class')):
            z.write(f, f.relative_to(wd).as_posix())
        z.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'offers-probe', 'version': '1.0.0',
                   'depends': {'farmersdelight': '*'}, 'entrypoints': {'main': ['offersprobe.FarmerOffersProbe::check']}}))
    env = {k: v for k, v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR',
           'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1', MCCHAJIAN_SHADOW_CLASSES=str(shadow), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(shadow),
               TEMP=str(wd), TMP=str(wd), USERPROFILE=str(wd), APPDATA=str(wd), LOCALAPPDATA=str(wd))
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    cmd = [str(args.host.resolve(strict=True)), '40', '--fast', '--no-probe', '--classes',
           os.pathsep.join([str(classes), str(ROOT / 'java/demo/build/classes')]),
           '--mods', str(mods), '--mc-version', '1.21.11']
    # Cold boot must create the config and use its defaults. Then disable the two features
    # in the real on-disk JSON and require the same installed factories to decline the offers.
    config = wd / 'config/farmersdelight-common.json'
    for enabled in (True, False):
        log = wd / ('host.log' if enabled else 'disabled.log')
        env['PROBE_EXPECT_TRADES'] = str(enabled).lower()
        with log.open('wb') as out, LimitedHost(cmd, cwd=wd, env=env, stdout=out, stderr=subprocess.STDOUT,
                                                memory=1024, cores=4) as host:
            host.wait(timeout=120)
        text = log.read_text(encoding='utf8', errors='replace')
        for line in text.splitlines():
            if line.startswith(('[farmer-offers]', '[mod] FAILED', '[mod] summary', '[mod] init id=farmersdelight ')):
                print(line[:1100], flush=True)
        begin = text.find('[mod] init id=farmersdelight entry=vectorwing.farmersdelight.FarmersDelight method=onInitialize()')
        end = text.find('[farmer-offers] PASS enabled=' + env['PROBE_EXPECT_TRADES'])
        if (host.returncode or 'G1-OK' not in text or '[mod] compat-stub' in text or '[mod] FAILED' in text
                or not 0 <= begin < end < text.find('[mod] init id=offers-probe ') or 'failed=0 jar-errors=0' not in text
                or 'ERROR FD ML Configs' in text):
            raise SystemExit(f'failed: {log}')
        data = json.loads(config.read_text(encoding='utf8'))
        for key in ('farmersBuyFDCrops', 'wanderingTraderSellsFDItems'):
            if data['crafting'][key] is not enabled:
                raise SystemExit(f'wrong setting {key}: {config}')
            data['crafting'][key] = False
        if enabled:
            config.write_text(json.dumps(data), encoding='utf8')


if __name__ == '__main__':
    main()
