"""Observe a real Fabric fire registration in the native host's world tick loop.

Run the same isolated scene with and without registrations; no client or network.
Shutdown flushes to private region copies only, which are then reopened for checks.
--fast skips sleeping; the world still uses its normal 30..39 tick delay.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

from fire_hooks_probe import PACK, ROOT
from limited_host import LimitedHost
from worldsim_probe import configure


SOURCE = '''
package fireworld;
import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.builtin.BlockStates;
import com.mcchajian.rt.event.TickEvent;
import com.mcchajian.rt.store.StoreView;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.fabricmc.fabric.impl.content.registry.FireBlockHooks;
import net.fabricmc.fabric.impl.content.registry.FlammableBlockRegistryImpl;
import net.minecraft.class_2246;

public class Probe {
    static final String[] TARGET = {"stone", "oak_planks", "birch_planks", "oak_slab[type=top,waterlogged=false]",
        "oak_slab[type=top,waterlogged=true]", "granite", "cobblestone", "andesite", "chest"};
    static final int[] initial = new int[TARGET.length];
    static final boolean[] changed = new boolean[TARGET.length], spread = new boolean[TARGET.length];
    static final int X = 6, Z = 6;
    static int y(int i) { return 202 + i * 10; }
    static void require(boolean b, String what) { if (!b) throw new AssertionError(what); }
    static void place(int x, int y, int state) {
        require(StoreView.getState(x, y, Z) == 0, "occupied fixture cell");
        require(NativeBridge.storeApplySilent(x, y, Z, state) == 1, "store write");
        require(StoreView.getState(x, y, Z) == state, "store readback");
        NativeBridge.queueEngineChange(x, y, Z, 0, state);
    }
    static boolean fire(int state) { return BlockRegistry.blockOfState(state) == BlockRegistry.findBlock("FIRE"); }
    public static void check() {
        var api = FlammableBlockRegistry.getDefaultInstance();
        require(api.getClass() == FlammableBlockRegistryImpl.class && class_2246.$FIRE instanceof FireBlockHooks,
                "expected the actual Fabric registry and woven Blocks.FIRE");
        boolean modified = "yes".equals(System.getenv("FIRE_WORLD_CHANGES"));
        if (modified) {
            api.add(class_2246.$STONE, 1, 1);
            api.add(class_2246.$STONE, 20000, 300);
            api.remove(class_2246.$OAK_PLANKS);
            api.remove(class_2246.$BIRCH_PLANKS);
            api.clear(class_2246.$BIRCH_PLANKS);
            api.add(class_2246.$OAK_SLAB, 20000, 300);
            api.add(class_2246.$GRANITE, 20000, 0);
            api.add(class_2246.$COBBLESTONE, 0, 300);
            api.add(class_2246.$ANDESITE, 20000, 300);
            api.clear(class_2246.$ANDESITE);
            api.add(class_2246.$CHEST, 0, 300);
        }
        require(api.get(class_2246.$BIRCH_PLANKS).getSpreadChance() == 20, "clear did not restore planks");
        require(api.get(class_2246.$OAK_PLANKS).getBurnChance() == (modified ? 0 : 5), "remove");
        require(api.get(class_2246.$STONE).getSpreadChance() == (modified ? 300 : 0), "stone");
        int support = BlockStates.resolve("obsidian").state, flame = BlockStates.resolve("fire").state;
        for (int i = 0; i < TARGET.length; ++i) {
            initial[i] = BlockStates.resolve(TARGET[i]).state;
            place(X, y(i)-1, support);
            place(X+1, y(i), initial[i]);
            place(X, y(i), flame);
        }
        Bootstrap.eventBus().register(TickEvent.class, event -> {
            try {
                for (int i = 0; i < TARGET.length; ++i) {
                    changed[i] |= StoreView.getState(X+1, y(i), Z) != initial[i];
                    spread[i] |= fire(StoreView.getState(X+1, y(i)+1, Z));
                    if (event.tick < 30) require(!changed[i] && !spread[i], "premature change");
                }
                if (event.tick == 620) {
                    for (int i = 0; i < TARGET.length; ++i) {
                        int actual = NativeBridge.storeGet(X+1, y(i), Z);
                        require(actual == StoreView.getState(X+1, y(i), Z), "stale view");
                        System.out.println("[fire-world] " + TARGET[i] + " initial=" + initial[i] + " final=" + actual
                                + " changed=" + changed[i] + " spread=" + spread[i]);
                    }
                    System.out.println("[fire-world] DONE tick=" + event.tick + " modified=" + modified);
                }
            } catch (Throwable e) { System.out.println("[fire-world] FAIL " + e); throw e; }
        });
    }
}
'''


def stage(wd, classes, shadow):
    rows = json.loads((PACK/'screened.json').read_text(encoding='utf8'))['rows']
    api, = [r for r in rows.values() if r['mod'] == 'fabric-api']
    jar = PACK/'jars'/api['file']
    if hashlib.sha512(jar.read_bytes()).hexdigest() != api['sha512']:
        raise ValueError('Fabric API hash mismatch')
    mods = wd/'mods'
    mods.mkdir()
    shutil.copy2(jar, mods)
    content = wd/'content.jar'
    with zipfile.ZipFile(jar) as z:
        module, = [n for n in z.namelist() if n.startswith('META-INF/jars/fabric-content-registries-v0-')]
        content.write_bytes(z.read(module))
    deps = (ROOT/'tools/codegen/deps-cp.txt').read_text(encoding='utf8').strip().strip('"')
    lib = Path(os.environ.get('ASTRIUM_MC_LIBRARIES', 'J:/MC-chajian/_testserver/libraries'))
    for group in ('com/mojang', 'io/netty', 'com/google/guava', 'com/google/code/gson', 'org/slf4j', 'it/unimi/dsi/fastutil'):
        for path in sorted((lib/group).glob('**/*.jar')):
            deps += ';' + str(path.resolve())
    fields = {}
    for line in (shadow.parent/'static-seeds.tsv').read_text(encoding='utf8').splitlines():
        parts = line.split('\t')
        if len(parts) == 4 and parts[0] == 'net/minecraft/class_2246' and parts[2] == 'block':
            fields[parts[3]] = parts[1]
    src = wd/'Probe.java'
    src.write_text(re.sub(r'\$([A-Z_]+)', lambda m: fields[m[1]], SOURCE), encoding='utf8')
    subprocess.run(['javac', '-encoding', 'UTF-8', '-proc:none', '-cp', f'{content};{shadow};{classes};{deps}',
                    '-d', str(wd), str(src)], check=True)
    with zipfile.ZipFile(mods/'fire-world.jar', 'w') as z:
        z.write(wd/'fireworld/Probe.class', 'fireworld/Probe.class')
        z.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'fire-world', 'version': '1.0.0',
                   'depends': {'fabric-content-registries-v0': '*'}, 'entrypoints': {'main': ['fireworld.Probe::check']}}))
    return deps


def run(wd, args, deps, changes):
    run_dir = wd/changes
    (run_dir/'tools/codegen').mkdir(parents=True)
    (run_dir/'tools/codegen/deps-cp.txt').write_text(deps, encoding='utf8')
    region = run_dir/'world/region'
    region.mkdir(parents=True)
    fixture = ROOT/'fixtures/world-20261209/region/r.0.0.mca'
    before = hashlib.sha256(fixture.read_bytes()).digest()
    shutil.copy2(fixture, region)
    env = {k:v for k,v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR',
           'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(MCCHAJIAN_SHADOW_CLASSES=str(args.shadow), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(args.shadow),
               FIRE_WORLD_CHANGES=changes, TEMP=str(run_dir), TMP=str(run_dir), USERPROFILE=str(run_dir),
               APPDATA=str(run_dir), LOCALAPPDATA=str(run_dir))
    if args.lite:
        env['ASTRIUM_LITE'] = '1'
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    cmd = [str(args.host.resolve(strict=True)), '625', '--fast', '--no-probe', '--classes',
           f'{args.classes};{ROOT / "java/demo/build/classes"}', '--mods', str(wd/'mods'), '--mc-version', '1.21.11',
           '--store-attach', str(region), '--store-area', '2']
    log = run_dir/'fire.log'
    with log.open('wb') as out, LimitedHost(cmd, cwd=run_dir, env=env, stdout=out, stderr=subprocess.STDOUT,
                                            memory=1024, cores=4) as host:
        host.wait(timeout=120)
    text = log.read_text(encoding='utf8', errors='replace')
    for line in text.splitlines():
        if '[fire-world]' in line or '[worldplay]' in line:
            print(changes, line, flush=True)
    required = ('G1-OK', '[mod] init id=fire-world ', '[mod] init id=fabric-content-registries-v0 ',
                '[mod] mixin transform net/minecraft/class_2358 <- net.fabricmc.fabric.mixin.content.registry.FireBlockMixin(',
                '[fire-world] DONE tick=620 modified=' + ('true' if changes == 'yes' else 'false'))
    if (host.returncode or text.count('[worldplay] Fabric fire snapshot blocks=') != 1
            or not all(x in text for x in required) or any(x in text for x in ('[mod] compat-stub', '[fire-world] FAIL',
                '[mod] FAILED id=fire-world ', '[mod] FAILED id=fabric-content-registries-v0 ', '[tick-guard] Exception'))
            or 'dirty=1 written=1' not in text or hashlib.sha256(fixture.read_bytes()).digest() != before):
        raise SystemExit(f'fire world probe failed: {log}')
    # Shutdown flushes engine writes even with --store-attach. Independently reload only the copy.
    rows = re.findall(r'\[fire-world\] (\S+) initial=\d+ final=(\d+) changed=(\w+) spread=(\w+)', text)
    lib = configure(args.host.with_name('mcchajian_bridge.dll'))
    store = lib.mc_store_create()
    if not store:
        raise SystemExit('could not create reload store')
    try:
        if lib.mc_store_load_region(store, os.fsencode(region), 0, 0, 2, 2, None) != 0:
            raise SystemExit(f'failed to reload {region}')
        for i, (block, state, _, _) in enumerate(rows):
            if lib.mc_store_get(store, 7, 202 + i*10, 6) != int(state):
                raise SystemExit(f'persisted state mismatch: {block} in {region}')
    finally:
        lib.mc_store_destroy(store)
    return {block: (changed == 'true', spread == 'true') for block, _, changed, spread in rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('shadow', type=Path)
    parser.add_argument('host', type=Path)
    parser.add_argument('--classes', type=Path, default=ROOT/'java/rt/build/classes')
    parser.add_argument('--named-shadow', type=Path)
    parser.add_argument('--lite', action='store_true')
    args = parser.parse_args()
    args.classes = args.classes.resolve(strict=True)
    args.shadow = args.shadow.resolve(strict=True)
    wd = Path(tempfile.mkdtemp(dir=PACK, prefix='fire-world-'))
    print(wd, flush=True)
    deps = stage(wd, args.classes, args.shadow)
    base, mod = [run(wd, args, deps, mode) for mode in ('no', 'yes')]
    unchanged = (False, False)
    if not (len(base) == len(mod) == 9 and base['stone'] == unchanged and mod['stone'] == (True, True)
            and base['oak_planks'][0] and mod['oak_planks'] == unchanged
            and base['birch_planks'][0] and mod['birch_planks'] == base['birch_planks']
            and mod['oak_slab[type=top,waterlogged=false]'] == (True, True)
            and mod['oak_slab[type=top,waterlogged=true]'] == unchanged
            and mod['granite'] == (False, True) and mod['cobblestone'] == (True, False)
            and mod['andesite'] == mod['chest'] == unchanged):
        raise SystemExit(f'world tick outcomes differ from expected: {base} -> {mod}')
    print('[fire-world] PASS real host, add/replace, remove/clear, independent odds, dry/wet, chest, disk hashes')


if __name__ == '__main__':
    main()
