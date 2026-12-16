"""Run a real, isolated Fabric flammability consumer in the limited native host (strict only).

Usage: python fire_hooks_probe.py <classes-real-intermediary> <host.exe> [--classes DIR]
       [--named-shadow DIR] [--oracle path/to/1.21.11/FireBlock.java | --standalone]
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

from limited_host import LimitedHost

ROOT = Path(__file__).resolve().parents[2]
PACK = ROOT / 'build/heavy-pack'

CONSUMER = '''
package firecheck;
import net.minecraft.*;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
import net.fabricmc.fabric.api.registry.FlammableBlockRegistry.Entry;
import net.fabricmc.fabric.impl.content.registry.FireBlockHooks;
import net.fabricmc.fabric.impl.content.registry.FlammableBlockRegistryImpl;
import com.mcchajian.rt.command.builtin.BlockStates;

public class Probe {
    static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
    static void pair(Entry e, int burn, int spread) {
        require(e != null && e.getBurnChance() == burn && e.getSpreadChance() == spread,
                "expected " + burn + "/" + spread + " got " + (e == null ? "null" : e.getBurnChance() + "/" + e.getSpreadChance()));
    }
    public static void check() throws Exception {
        class_2248 fire = class_2246.field_10036, stone = class_2246.field_10340;
        require(fire instanceof class_2358 && fire instanceof FireBlockHooks, "missing real FireBlockHooks");
        ClassLoader mods = Probe.class.getClassLoader(), shadows = fire.getClass().getClassLoader();
        require(shadows != mods && FireBlockHooks.class.getClassLoader() == mods
                && Class.forName(FireBlockHooks.class.getName(), false, shadows) == FireBlockHooks.class,
                "duplicate Fabric interface or shadow tree");
        FlammableBlockRegistry api = FlammableBlockRegistry.getDefaultInstance();
        require(api.getClass() == FlammableBlockRegistryImpl.class && api.getClass().getClassLoader() == mods
                && api == FlammableBlockRegistry.getInstance(fire), "registry identity");
        try {
            FlammableBlockRegistry.getInstance(stone);
            throw new AssertionError("ordinary block accepted as fire");
        } catch (RuntimeException expected) {
            require(expected.getMessage().startsWith("Not a hookable fire block"), "unexpected rejection");
        }
        pair(api.get(stone), 0, 0);
        pair(api.get(class_2246.field_10161), 5, 20);
        pair(api.get(class_2246.field_10375), 15, 100);
        // ORACLE
        class_2248 custom = new class_2248(), other = new class_2248();
        Entry value = new Entry(17, 43);
        api.add(custom, value);
        require(api.get(custom) == value && ((FlammableBlockRegistryImpl)api).getFabric(custom) == value,
                "entry did not reach Fabric map");
        pair(((FireBlockHooks)fire).fabric_getVanillaEntry(custom.method_9564()), 17, 43);
        pair(api.get(other), 0, 0);
        class_2358 separate = new class_2358(new class_4970.class_2251());
        FlammableBlockRegistry second = FlammableBlockRegistry.getInstance(separate);
        require(second != api, "independent fires share registry");
        second.add(custom, 7, 9);
        pair(((FireBlockHooks)separate).fabric_getVanillaEntry(custom.method_9564()), 7, 9);
        pair(api.get(custom), 17, 43);
        class_2248 slab = class_2246.field_10119;
        class_2680 wet = new class_2680();
        wet.shadowStateId(BlockStates.resolve("oak_slab[waterlogged=true]").state);
        pair(((FireBlockHooks)fire).fabric_getVanillaEntry(wet), 0, 0);
        api.add(slab, 21, 33);
        pair(api.get(slab), 21, 33);
        pair(((FireBlockHooks)fire).fabric_getVanillaEntry(slab.method_9564()), 21, 33);
        pair(((FireBlockHooks)fire).fabric_getVanillaEntry(wet), 0, 0);
        api.remove(slab);
        pair(api.get(slab), 0, 0); // remove installs Fabric's REMOVED entry; clear erases it
        require(api.get(slab) == ((FlammableBlockRegistryImpl)api).getFabric(slab), "missing REMOVED marker");
        pair(((FireBlockHooks)fire).fabric_getVanillaEntry(slab.method_9564()), 0, 0);
        api.clear(slab);
        pair(api.get(slab), 5, 20);
        System.out.println("[fire-check] PASS real interface, guard, register/get, independent fires, waterlogging, remove/clear");
    }
}
'''


# Dedicated-server boundary check. No Fabric API jars or hook classes are staged in this mode.
STANDALONE = '''
package firecheck;
import net.minecraft.*;
import net.fabricmc.api.*;
import java.util.Arrays;

public class Probe {
    @Environment(EnvType.CLIENT) static int clientField;
    @Environment(EnvType.CLIENT) static int client() { return -1; }
    @Environment(EnvType.CLIENT) static class ClientType {}
    @Environment(EnvType.SERVER) static int server() { return 19; }
    static int client(int i) { return i; } // overload must survive
    static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
    static void tool(class_9886 tool, String name) {
        class_6862 block = tool.comp_2930(), item = tool.comp_2935();
        require(block.comp_327().toString().equals("minecraft:incorrect_for_" + name + "_tool")
                && block.comp_326().method_29177().toString().equals("minecraft:block"), name + " block tag");
        require(item.comp_327().toString().equals("minecraft:" + name + "_tool_materials")
                && item.comp_326().method_29177().toString().equals("minecraft:item"), name + " item tag");
    }
    static double volume(class_265 shape) {
        double[] v = {0};
        shape.method_1089(new class_259.class_260() {
            @Override public void consume(double x, double y, double z, double X, double Y, double Z) {
                require(x < X && y < Y && z < Z, "nonpositive volume");
                v[0] += (X - x) * (Y - y) * (Z - z);
            }
        });
        return v[0];
    }
    static void shapes() {
        class_265 a = class_2248.method_9541(0, 0, 0, 16, 16, 16);
        class_265 b = a.method_1096(.5, .5, .5);
        require(volume(a) == 1 && volume(b) == 1, "block units / move");
        class_247[] ops = {class_247.field_16897, class_247.field_16885, class_247.field_16893, class_247.field_16894,
                class_247.field_16886, class_247.field_16898, class_247.field_16892, class_247.field_16888,
                class_247.field_16896, class_247.field_16890, class_247.field_16887, class_247.field_16889,
                class_247.field_16891, class_247.field_16899, class_247.field_1366, class_247.field_16895};
        for (int mask = 0; mask < ops.length; mask++) {
            for (int k = 0; k < 4; k++) require(ops[mask].apply(k >= 2, k % 2 == 1) == ((mask & (1 << k)) != 0), "op " + mask);
            if ((mask & 1) != 0) {
                try { class_259.method_1072(a, b, ops[mask]); throw new AssertionError("unbounded join"); }
                catch (IllegalArgumentException expected) {}
            } else {
                double expected = Integer.bitCount(mask & 6) * .875 + ((mask & 8) != 0 ? .125 : 0);
                require(volume(class_259.method_1072(a, b, ops[mask])) == expected, "overlap: " + mask);
            }
        }
        require(!class_259.method_1074(a, a.method_1096(1,0,0), class_247.field_16896), "touching faces");
        require(class_259.method_1081(0,0,0,1e-8,1,1).method_1110(), "sub-epsilon box");
        require(Math.abs(volume(class_259.method_1081(-.2,0,0,.35,1,1)) - .55) < 1e-12, "real coordinates");
        try { class_259.method_1081(1,0,0,0,1,1); throw new AssertionError("inverted box"); }
        catch (IllegalArgumentException expected) {}
    }
    public static void check() throws Exception {
        require(server() == 19 && client(2) == 2, "server member / overload");
        try { Probe.class.getDeclaredMethod("client"); throw new AssertionError("client method"); }
        catch (NoSuchMethodException expected) {}
        try { Probe.class.getDeclaredField("clientField"); throw new AssertionError("client field"); }
        catch (NoSuchFieldException expected) {}
        try { Class.forName("firecheck.Probe$ClientType"); throw new AssertionError("client type"); }
        catch (NoClassDefFoundError expected) { require(expected.getMessage().contains("@Environment(CLIENT)"), "wrong failure"); }
        class_2248 custom = new class_2248();
        require(custom.method_9564().field_24739 == custom, "state owner without Fabric");
        require(Arrays.stream(class_2246.field_10036.getClass().getInterfaces())
                .noneMatch(i -> i.getName().endsWith(".FireBlockHooks")), "unrequested FireBlockHooks");
        tool(class_9886.field_52585, "wooden"); tool(class_9886.field_52586, "stone");
        tool(class_9886.field_61350, "copper"); tool(class_9886.field_52587, "iron");
        tool(class_9886.field_52588, "diamond"); tool(class_9886.field_52589, "gold");
        tool(class_9886.field_52590, "netherite");
        shapes();
        System.out.println("[fire-check] PASS no Fabric API, owner, environment, 14 tool tags, shapes/16 operations");
    }
}
'''


def oracle_checks(source, shadow):
    entries = re.findall(r'fireBlock\.setFlammable\(Blocks\.(\w+), (\d+), (\d+)\);',
                         source.read_text(encoding='utf8'))
    if len(entries) != 206 or len({name for name, _, _ in entries}) != 206:
        raise ValueError('expected 206 unique 1.21.11 FireBlock.bootStrap entries')
    fields = {}
    for line in (shadow.parent/'static-seeds.tsv').read_text(encoding='utf8').splitlines():
        parts = line.split('\t')
        if len(parts) == 4 and parts[0] == 'net/minecraft/class_2246' and parts[2] == 'block':
            fields[parts[3]] = parts[1]
    return '\n'.join(f'pair(api.get(class_2246.{fields[name]}), {a}, {b});' for name, a, b in entries)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('shadow', type=Path)
    parser.add_argument('host', type=Path)
    parser.add_argument('--classes', type=Path, default=ROOT/'java/rt/build/classes')
    parser.add_argument('--named-shadow', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--oracle', type=Path)
    mode.add_argument('--standalone', action='store_true', help='verify state owner, server-only classloading, tags and shapes without Fabric API')
    args = parser.parse_args()
    classes = args.classes.resolve(strict=True)
    shadow = args.shadow.resolve(strict=True)
    PACK.mkdir(parents=True, exist_ok=True)
    wd = Path(tempfile.mkdtemp(dir=PACK, prefix='fire-check-'))
    print(wd, flush=True)
    mods = wd/'mods'
    mods.mkdir()
    sources = [wd/'Probe.java']
    content = wd/'content.jar'
    if args.standalone:
        # Compile-time annotations only: no net.fabricmc classes are put in the test jar.
        for name, decl in [('Environment', '@interface Environment { EnvType value(); }'),
                           ('EnvType', 'enum EnvType { SERVER, CLIENT }')]:
            sources.append(wd/f'{name}.java')
            sources[-1].write_text(f'package net.fabricmc.api; public {decl}', encoding='utf8')
    else:
        rows = json.loads((PACK/'screened.json').read_text(encoding='utf8'))['rows']
        api, = [r for r in rows.values() if r['mod'] == 'fabric-api']
        jar = PACK/'jars'/api['file']
        if hashlib.sha512(jar.read_bytes()).hexdigest() != api['sha512']:
            raise ValueError(f'Fabric API hash mismatch: {jar}')
        shutil.copy2(jar, mods)
        with zipfile.ZipFile(jar) as z:
            module, = [n for n in z.namelist() if n.startswith('META-INF/jars/fabric-content-registries-v0-')]
            content.write_bytes(z.read(module))
    deps = (ROOT/'tools/codegen/deps-cp.txt').read_text(encoding='utf8').strip().strip('"')
    lib = Path(os.environ.get('ASTRIUM_MC_LIBRARIES', 'J:/MC-chajian/_testserver/libraries'))
    for group in ('com/mojang', 'io/netty', 'com/google/guava', 'com/google/code/gson', 'org/slf4j', 'it/unimi/dsi/fastutil'):
        for path in sorted((lib/group).glob('**/*.jar')):
            deps += ';' + str(path.resolve())
    (wd/'tools/codegen').mkdir(parents=True)
    (wd/'tools/codegen/deps-cp.txt').write_text(deps, encoding='utf8')
    checks = oracle_checks(args.oracle, shadow) if args.oracle else ''
    sources[0].write_text(STANDALONE if args.standalone else CONSUMER.replace('// ORACLE', checks), encoding='utf8')
    subprocess.run(['javac', '-encoding', 'UTF-8', '-proc:none', '-cp', f'{content};{shadow};{classes};{deps}',
                    '-d', str(wd), *map(str, sources)], check=True)
    with zipfile.ZipFile(mods/'fire-check.jar', 'w') as z:
        for cls in (wd/'firecheck').glob('*.class'):
            z.write(cls, f'firecheck/{cls.name}')
        z.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'fire-check', 'version': '1.0.0',
                   'depends': {} if args.standalone else {'fabric-content-registries-v0': '*'},
                   'entrypoints': {'main': ['firecheck.Probe::check']}}))
    env = {k:v for k,v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR',
           'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1', MCCHAJIAN_SHADOW_CLASSES=str(shadow), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(shadow),
               TEMP=str(wd), TMP=str(wd), USERPROFILE=str(wd), APPDATA=str(wd), LOCALAPPDATA=str(wd))
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    cmd = [str(args.host.resolve(strict=True)), '40', '--fast', '--no-probe', '--classes',
           f'{classes};{ROOT / "java/demo/build/classes"}', '--mods', str(mods), '--mc-version', '1.21.11']
    log = wd/'fire.log'
    with log.open('wb') as out, LimitedHost(cmd, cwd=wd, env=env, stdout=out, stderr=subprocess.STDOUT,
                                            memory=1024, cores=4) as host:
        host.wait(timeout=120)
    text = log.read_text(encoding='utf8', errors='replace')
    woven = '[mod] mixin transform net/minecraft/class_2358 <- net.fabricmc.fabric.mixin.content.registry.FireBlockMixin(' in text
    if (host.returncode or 'G1-OK' not in text or '[mod] compat-stub' in text or '[fire-check] PASS' not in text
            or '[mod] init id=fire-check ' not in text or '[mod] FAILED id=fire-check ' in text
            or woven == args.standalone or (not args.standalone and ('[mod] init id=fabric-content-registries-v0 ' not in text
                or '[mod] FAILED id=fabric-content-registries-v0 ' in text))):
        raise SystemExit(f'fire hook probe failed, see {log}')
    print(next(line for line in text.splitlines() if line.startswith('[fire-check] PASS')),
          f'oracle={len(checks.splitlines())}', flush=True)


if __name__ == '__main__':
    main()
