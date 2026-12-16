"""Strict Fabric 1.21.11 integration test. No direct calls into host runtime or event invokers."""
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

PROBE = r'''
package registrycheck;
import net.minecraft.*;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricTrackedDataRegistry;
import net.fabricmc.fabric.impl.object.builder.FabricTrackedDataRegistryImpl;
import net.fabricmc.fabric.api.event.registry.*;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerType;
import net.fabricmc.fabric.impl.registry.sync.ListenableRegistry;
import java.util.*;
import java.nio.ByteBuffer;

@SuppressWarnings({"rawtypes", "unchecked"})
public class Probe {
    static void require(boolean b, String what) {
        if (!b) throw new AssertionError(what);
    }
    static class_2960 id(String path) { return class_2960.method_60655("registrycheck", path); }
    static class IntCodec implements class_9139 {
        public void encode(Object buf, Object value) { ((ByteBuffer)buf).putInt((Integer)value); }
        public Object decode(Object buf) { return ((ByteBuffer)buf).getInt(); }
    }
    // Shadow types have the actual JVM descriptors but not Minecraft's generic signatures.
    // Ask Fabric itself for events via their erased signatures, without patching any module.
    static Event<RegistryEntryAddedCallback<Object>> additions(class_2378 r) throws Exception {
        return (Event)RegistryEntryAddedCallback.class.getMethod("event", class_2378.class).invoke(null, r);
    }
    static Event<RegistryIdRemapCallback<Object>> remaps(class_2378 r) throws Exception {
        return (Event)RegistryIdRemapCallback.class.getMethod("event", class_2378.class).invoke(null, r);
    }
    static void all(class_2378 r, java.util.function.Consumer<class_6880.class_6883> consumer) throws Exception {
        RegistryEntryAddedCallback.class.getMethod("allEntries", class_2378.class, java.util.function.Consumer.class)
                .invoke(null, r, consumer);
    }
    static void verify(class_2378 r, int raw, class_2960 key, Object value) {
        require(raw >= 0 && r.method_10206(value) == raw && r.method_10200(raw) == value, "raw id " + raw);
        require(r.method_63535(key) == value && key.equals(r.method_10221(value)), "name " + key);
        Object holder = r.method_10223(key).orElseThrow();
        require(holder == r.method_40265(raw).orElseThrow() && ((class_6880)holder).comp_349() == value,
                "holder for " + key);
    }
    static void tracked() throws Exception {
        var table = class_2943.field_13328;
        require(table.method_10204() == 39 && table == class_2943.getField_13328()
                && FabricTrackedDataRegistryImpl.hasStoredVanillaHandlers(), "no automatic vanilla snapshot");
        var vanilla = new ArrayList<class_2941>();
        table.iterator().forEachRemaining(v -> vanilla.add((class_2941)v));
        require(vanilla.size() == 39 && vanilla.get(8) == class_2943.field_13323
                && vanilla.get(14) == class_2943.field_13312 && vanilla.get(38) == class_2943.field_64258,
                "misordered vanilla handlers");
        var register = FabricTrackedDataRegistry.class.getMethod("register", class_2960.class, class_2941.class);
        var get = FabricTrackedDataRegistry.class.getMethod("get", class_2960.class);
        var getId = FabricTrackedDataRegistry.class.getMethod("getId", class_2941.class);
        var external = class_2941.method_56031(new IntCodec());
        var late = class_2941.method_56031(new IntCodec());
        class_2943.method_12720(external);
        require(class_2943.method_12719(external) == 39 && class_2943.method_12719(late) == -1, "raw registration");
        for (var handler : List.of(vanilla.get(8), external)) {
            try {
                register.invoke(null, id("duplicate"), handler);
                throw new AssertionError("accepted an existing handler");
            } catch (java.lang.reflect.InvocationTargetException e) {
                require(e.getCause() instanceof IllegalArgumentException && e.getCause().getMessage().contains("previously added"),
                        "wrong handler failure: " + e.getCause());
            }
        }
        var codec = new IntCodec();
        var first = class_2941.method_56031(codec);
        var second = class_2941.method_56031(codec);
        register.invoke(null, id("one"), first);
        require(class_2943.method_12721(39) == first && class_2943.method_12719(external) == 40, "first reorder");
        class_2943.method_12720(late);
        register.invoke(null, id("two"), second);
        require(get.invoke(null, id("one")) == first && get.invoke(null, id("two")) == second
                && id("one").equals(getId.invoke(null, first)) && id("two").equals(getId.invoke(null, second))
                && getId.invoke(null, late) == null && get.invoke(null, id("duplicate")) == null, "Fabric lookup");
        var expected = new ArrayList<>(vanilla);
        expected.addAll(List.of(first, second, external, late));
        require(table.method_10204() == 43 && table == class_2943.field_13328, "table identity or size");
        for (int i = 0; i < expected.size(); ++i) {
            require(class_2943.method_12721(i) == expected.get(i) && class_2943.method_12719(expected.get(i)) == i,
                    "bad remap at " + i);
        }
        var stream = class_2943.method_12721(40).codec();
        ByteBuffer buf = ByteBuffer.allocate(4);
        stream.encode(buf, -20000123);
        require(stream == codec && stream.decode(buf.flip()).equals(-20000123) && !buf.hasRemaining(), "codec after remap");
        System.out.println("[tracked-check] PASS vanilla=39 fabric=2 external=2 duplicate=refused codec=roundtrip");
    }
    public static void check() throws Exception {
        tracked();
        class_2378 menus = class_7923.field_41187;
        ClassLoader mods = Probe.class.getClassLoader(), shadows = class_2378.class.getClassLoader();
        Event<RegistryEntryAddedCallback<Object>> added = additions(menus);
        require(mods != shadows && ListenableRegistry.class.getClassLoader() == mods
                && Class.forName(ListenableRegistry.class.getName(), false, shadows) == ListenableRegistry.class
                && added.getClass().getClassLoader() == mods && added == ((ListenableRegistry)menus).fabric_getAddObjectEvent(),
                "real Fabric event or loader identity");
        List<Object> notifications = new ArrayList<>();
        List<class_2960> names = new ArrayList<>();
        added.register((raw, key, value) -> {
            verify(menus, raw, key, value);
            notifications.add(value);
            names.add(key);
        });
        int before = menus.method_10204();
        require(notifications.isEmpty(), "event.register must not replay");
        var type = new ExtendedScreenHandlerType((index, player, data) -> {
            throw new UnsupportedOperationException("probe tests registration only");
        }, new IntCodec());
        class_2960 name = id("extended");
        class_2378.method_10230(menus, name, type);
        require(notifications.size() == 1 && notifications.get(0) == type && names.get(0) == name,
                "menu listener did not receive the actual registered entry once");
        verify(menus, before, name, type);
        // Read, never populate, Fabric's private consumer map. The only writer is its real listener.
        var field = Class.forName("net.fabricmc.fabric.impl.screenhandler.Networking").getDeclaredField("CODEC_BY_ID");
        field.setAccessible(true);
        require(((Map)field.get(null)).get(name) == type.getPacketCodec(), "Fabric Networking missed registration");
        List<class_6880.class_6883> replay = new ArrayList<>();
        all(menus, replay::add);
        require(replay.size() == before + 1 && replay.get(before).comp_349() == type, "menu replay");
        var next = new class_3917();
        var key = class_5321.method_29179(menus.method_46765(), id("next"));
        var ref = class_2378.method_47984(menus, key, next);
        require(replay.size() == before + 2 && replay.getLast() == ref && ref.method_40237() == key
                && ref.comp_349() == next && notifications.size() == 2 && notifications.getLast() == next,
                "registerForHolder identity or notification count");
        verify(menus, before + 1, id("next"), next);
        try {
            class_2378.method_10230(menus, name, new class_3917());
            throw new AssertionError("duplicate accepted");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("duplicate key"), "wrong duplicate failure");
        }
        require(notifications.size() == 2 && replay.size() == before + 2 && menus.method_10204() == before + 2,
                "rejected writes notified listeners");
        var customKey = class_5321.method_29180(id("example"));
        class_2378 root = class_7923.field_41167;
        List<Object> roots = new ArrayList<>();
        additions(root).register((raw, k, v) -> {
            if (k.equals(id("example"))) {
                verify(root, raw, k, v);
                roots.add(v);
            }
        });
        var builder = (FabricRegistryBuilder)FabricRegistryBuilder.class.getMethod("createSimple", class_5321.class)
                .invoke(null, customKey);
        class_2370 custom = (class_2370)builder.buildAndRegister();
        require(custom.method_46765() == customKey && roots.size() == 1 && roots.getFirst() == custom,
                "public and writable root diverged");
        require(additions(custom) != added
                && remaps(custom) == ((ListenableRegistry)custom).fabric_getRemapEvent(),
                "wrong registry events");
        int[] calls = {0, 0};
        remaps(custom).register(state -> calls[1]++);
        var first = new Object();
        class_2378.method_10226(custom, "registrycheck:first", first);
        List<class_6880.class_6883> holders = new ArrayList<>();
        all(custom, holders::add);
        require(holders.size() == 1 && holders.getFirst().comp_349() == first, "custom replay");
        additions(custom).register((raw, k, v) -> {
            verify(custom, raw, k, v);
            require(++calls[0] == raw, "duplicate or skipped callback");
        });
        Object second = new Object();
        class_5321 secondKey = class_5321.method_29179(customKey, id("second"));
        var secondRef = custom.method_10272(secondKey, second, class_9248.field_49136);
        require(holders.size() == 2 && holders.getLast() == secondRef && secondRef.method_40237() == secondKey,
                "direct MappedRegistry.register identity");
        var stop = new IllegalArgumentException("listener failure");
        additions(custom).register((raw, k, v) -> { throw stop; });
        Object third = new Object();
        try {
            class_2378.method_10226(custom, "registrycheck:third", third);
            throw new AssertionError("listener error swallowed");
        } catch (IllegalArgumentException expected) {
            require(expected == stop, "wrapped or unrelated failure");
        }
        verify(custom, 2, id("third"), third);
        require(calls[0] == 2 && calls[1] == 0 && holders.size() == 3 && notifications.size() == 2,
                "cross-registry notification or spurious remap");
        System.out.println("[registry-check] PASS menu=" + name + " rawId=" + before + " next=" + (before+1)
                + " FabricNetworking=codec-identity replay=" + replay.size() + " mapped=3 listener-error=propagated");
    }
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('shadow', type=Path)
    parser.add_argument('host', type=Path)
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--named-shadow', type=Path)
    args = parser.parse_args()
    shadow, classes = (p.resolve(strict=True) for p in (args.shadow, args.classes))
    base = ROOT / 'build/listener8'
    base.mkdir(parents=True, exist_ok=True)
    wd = Path(tempfile.mkdtemp(dir=base, prefix='registry-'))
    print(wd, flush=True)
    mods = wd / 'mods'
    mods.mkdir()
    rows = json.loads((PACK / 'screened.json').read_text(encoding='utf8'))['rows']
    api, = [r for r in rows.values() if r['mod'] == 'fabric-api']
    jar = PACK / 'jars' / api['file']
    if hashlib.sha512(jar.read_bytes()).hexdigest() != api['sha512']:
        raise ValueError(f'Fabric API hash mismatch: {jar}')
    shutil.copy2(jar, mods)
    compile_only = []
    with zipfile.ZipFile(jar) as z:
        for module in ('fabric-api-base', 'fabric-registry-sync-v0', 'fabric-screen-handler-api-v1', 'fabric-object-builder-api-v1'):
            entry, = [n for n in z.namelist() if n.startswith('META-INF/jars/' + module + '-')]
            target = wd / Path(entry).name
            target.write_bytes(z.read(entry))
            compile_only.append(str(target))
    deps = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf8').strip().strip('"')
    lib = Path(os.environ.get('ASTRIUM_MC_LIBRARIES', 'J:/MC-chajian/_testserver/libraries'))
    for group in ('com/mojang', 'io/netty', 'com/google/guava', 'com/google/code/gson', 'org/slf4j', 'it/unimi/dsi/fastutil'):
        for path in sorted((lib / group).glob('**/*.jar')):
            deps += ';' + str(path.resolve())
    (wd / 'tools/codegen').mkdir(parents=True)
    (wd / 'tools/codegen/deps-cp.txt').write_text(deps, encoding='utf8')
    src = wd / 'Probe.java'
    src.write_text(PROBE, encoding='utf8')
    cp = ';'.join([*compile_only, str(shadow), str(classes), deps])
    if subprocess.call(['javac', '--release', '21', '-encoding', 'UTF-8', '-proc:none', '-cp', cp,
                        '-d', str(wd), str(src)]):
        raise SystemExit(f'probe compilation failed: {src}')
    with zipfile.ZipFile(mods / 'registry-check.jar', 'w') as z:
        for cls in (wd / 'registrycheck').glob('*.class'):
            z.write(cls, f'registrycheck/{cls.name}')
        z.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'registry-check', 'version': '1.0.0',
                   'depends': {'fabric-screen-handler-api-v1': '*', 'fabric-registry-sync-v0': '*', 'fabric-object-builder-api-v1': '*'},
                   'entrypoints': {'main': ['registrycheck.Probe::check']}}))
    env = {k: v for k, v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR',
           'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1', MCCHAJIAN_SHADOW_CLASSES=str(shadow), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(shadow),
               TEMP=str(wd), TMP=str(wd), USERPROFILE=str(wd), APPDATA=str(wd), LOCALAPPDATA=str(wd))
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    cmd = [str(args.host.resolve(strict=True)), '40', '--fast', '--no-probe', '--classes',
           f'{classes};{ROOT / "java/demo/build/classes"}', '--mods', str(mods), '--mc-version', '1.21.11']
    log = wd / 'registry.log'
    with log.open('wb') as out, LimitedHost(cmd, cwd=wd, env=env, stdout=out, stderr=subprocess.STDOUT,
                                            memory=1024, cores=4) as host:
        host.wait(timeout=120)
    text = log.read_text(encoding='utf8', errors='replace')
    expected = {'fabric-registry-sync-v0', 'fabric-screen-handler-api-v1', 'fabric-object-builder-api-v1', 'registry-check'}
    initialized = set(re.findall(r'^\[mod\] init id=(\S+)', text, re.M))
    if (host.returncode or 'G1-OK' not in text or '[mod] compat-stub' in text or '[registry-check] PASS' not in text
            or '[mod] FAILED' in text or not expected <= initialized
            or 'EntityDataSerializersMixin(inline register HEAD, clinit TAIL)' not in text
            or '[tracked-check] PASS vanilla=39 fabric=2 external=2' not in text
            or not re.search(r'^\[mod\] summary .* failed=0 jar-errors=0 ', text, re.M)):
        raise SystemExit(f'registry listener probe failed, see {log}')
    for line in text.splitlines():
        if line.startswith(('[registry-check] PASS', '[tracked-check] PASS')):
            print(line, flush=True)


if __name__ == '__main__':
    main()
