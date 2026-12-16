"""Check real Friends&Foes enum declarations in a host, independently of root init status."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from heavy_join_probe import prepare_mods, write_deps_cp
from limited_host import LimitedHost

ROOT = Path(__file__).resolve().parents[2]
PACK = ROOT / 'build/heavy-pack'

PROBE = r'''package spawncheck;
import com.faboslav.friendsandfoes.common.platform.CustomSpawnGroup;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import java.util.EnumSet;
import net.minecraft.*;

@SuppressWarnings("unchecked")
public final class Groups {
    static void require(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }
    static void hives() {
        var states = new java.util.HashSet<class_2680>();
        int bound = 0;
        for (String wood : "acacia bamboo birch cherry crimson dark_oak jungle mangrove spruce pale_oak warped".split(" ")) {
            var id = class_2960.method_60654("friendsandfoes:" + wood + "_beehive");
            var hive = (class_4481)class_7923.field_41175.method_17966(id).orElseThrow();
            var item = (class_1747)class_7923.field_41178.method_17966(id).orElseThrow();
            var holder = (class_6880)class_7923.field_41128.method_10223(id).orElseThrow();
            var poi = (class_4158)holder.comp_349();
            var stack = new class_1799(item, 1);
            var props = (class_9275)stack.method_58694(class_9334.field_49623);
            var bees = (class_10706)stack.method_58694(class_9334.field_49624);
            require(item.method_7711() == hive && stack.method_7914() == 64 && props.comp_2381().equals(java.util.Map.of("honey_level", "0"))
                    && bees.comp_3585().isEmpty() && props.method_57415(hive.method_9564()) == hive.method_9564(), "item " + id);
            require(poi.comp_816() == 1 && poi.comp_817() == 1 && poi.comp_815().size() == 24
                    && poi.comp_815().equals(class_7477.method_43988(hive)), "POI " + id);
            for (Object value : hive.method_9595().method_11662()) {
                var state = (class_2680)value;
                require(states.add(state) && state.method_26204() == hive && state.shadowStateId() == -1
                        && poi.method_35159(state), "state " + id);
                if (class_7477.method_46397(state)) {
                    require(class_7477.method_43989(state).orElseThrow() == holder, "wrong POI holder " + id);
                    ++bound;
                }
            }
        }
        var egg = (class_2248)class_7923.field_41175.method_17966(class_2960.method_60654("friendsandfoes:crab_egg")).orElseThrow();
        require(egg.method_9595().method_11662().size() == 12 && egg.method_9564().method_11654(class_2741.field_12509).equals(1)
                && egg.method_9564().method_11654(class_2741.field_12530).equals(0), "crab egg");
        require(states.size() == 264 && (bound == 0 || bound == 264), "partial registration");
        System.out.println("[spawn-groups] hives=11 states=264 crab=12 indexed=" + bound);
    }
    public static void test() throws Exception {
        var groups = class_1311.values();
        require(groups.length == 10 && groups[0] == class_1311.field_6302 && groups[7] == class_1311.field_17715
                && groups[7].method_6134() == -1 && groups[6].method_27919() == 64, "vanilla order");
        require(groups[8] == CustomSpawnGroup.getGlaresCategory() && groups[9] == CustomSpawnGroup.getRascalsCategory(),
                "mod lookup");
        require(EnumSet.allOf(class_1311.class).size() == 10 && class_1311.class.getEnumConstants()[9] == groups[9],
                "reflection");
        Codec<class_1311> codec = class_1311.field_24655;
        for (int i = 0; i < groups.length; ++i) {
            var g = groups[i];
            String name = g.method_6133();
            require(g.ordinal() == i && class_1311.valueOf(g.name()) == g && class_1311.shadowFromOrdinal(i) == g
                    && class_1311.class.getField(g.name()).get(null) == g, "enum " + i);
            if (i >= 8) {
                String key = i == 8 ? "glares" : "rascals";
                require(name.equals("friendsandfoes:" + key) && g.name().equals("FRIENDSANDFOES_" + key.toUpperCase(java.util.Locale.ROOT))
                        && g.method_6134() == (i == 8 ? 15 : 1) && g.method_6136() && !g.method_6135()
                        && g.method_27919() == 128 && g.method_27920() == 32, "custom constructor " + i);
            }
            require(g.method_15434().equals(name) && codec.encodeStart(JsonOps.INSTANCE, g).getOrThrow().equals(new JsonPrimitive(name))
                    && codec.parse(JsonOps.INSTANCE, new JsonPrimitive(name)).getOrThrow() == g
                    && codec.encodeStart(JsonOps.COMPRESSED, g).getOrThrow().equals(new JsonPrimitive(i))
                    && codec.parse(JsonOps.COMPRESSED, new JsonPrimitive(i)).getOrThrow() == g, "category codecs " + i);
        }
        hives();
        groups[8] = null;
        require(class_1311.values()[8] != null && codec.parse(JsonOps.COMPRESSED, new JsonPrimitive(10)).error().isPresent()
                && codec.parse(JsonOps.INSTANCE, new JsonPrimitive("friendsandfoes:missing")).error().isPresent(), "bounds");
        System.out.println("[spawn-groups] PASS vanilla=8 extra=2 caps=15,1 fields=10 text=10 compressed=10");
    }
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('shadow', type=Path)
    parser.add_argument('host', type=Path)
    parser.add_argument('--named-shadow', type=Path)
    parser.add_argument('--classes', type=Path, default=ROOT / 'java/rt/build/classes')
    parser.add_argument('--require-root', action='store_true', help='additionally require successful initialization of the mod itself')
    args = parser.parse_args()
    shadow = args.shadow.resolve(strict=True)
    wd = Path(tempfile.mkdtemp(prefix='spawn-groups-', dir=ROOT / 'build'))
    print(wd, flush=True)
    rows = json.loads((PACK / 'screened.json').read_text(encoding='utf-8'))['rows']
    mods, _, jars = prepare_mods(PACK, rows, 'friends-and-foes', wd)
    jar, = [mods / j['file'] for j in jars if j['mod'] == 'friendsandfoes']
    write_deps_cp(wd)
    cp = (wd / 'tools/codegen/deps-cp.txt').read_text(encoding='utf8')
    src = wd / 'Groups.java'
    src.write_text(PROBE, encoding='utf8')
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-proc:none', '-cp',
                    os.pathsep.join([str(shadow), str(jar), cp]), '-d', str(wd), str(src)], check=True)
    # Depend on the same API and sort after the root. A direct dependency would suppress
    # the observer on any later initialization error, losing the partial-registration check.
    with zipfile.ZipFile(mods / 'zzz-groups-check.jar', 'w') as z:
        z.write(wd / 'spawncheck/Groups.class', 'spawncheck/Groups.class')
        z.writestr('fabric.mod.json', json.dumps({'schemaVersion': 1, 'id': 'groups-check', 'version': '1.0.0',
                    'depends': {'fabric-api': '*'}, 'entrypoints': {'main': ['spawncheck.Groups::test']}}))
    env = {k: v for k, v in os.environ.items() if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR',
           'COMSPEC', 'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1', MCCHAJIAN_SHADOW_CLASSES=str(shadow), MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(shadow),
               TEMP=str(wd), TMP=str(wd), USERPROFILE=str(wd), APPDATA=str(wd), LOCALAPPDATA=str(wd))
    if args.named_shadow:
        env['MCCHAJIAN_SHADOW_DIR'] = str(args.named_shadow.resolve(strict=True))
    cmd = [str(args.host.resolve(strict=True)), '40', '--fast', '--no-probe', '--classes',
           os.pathsep.join([str(args.classes.resolve(strict=True)), str(ROOT / 'java/demo/build/classes')]),
           '--mods', str(mods), '--mc-version', '1.21.11']
    log = wd / 'host.log'
    with log.open('wb') as out, LimitedHost(cmd, cwd=wd, env=env, stdout=out, stderr=subprocess.STDOUT,
                                            memory=1024, cores=4) as host:
        host.wait(timeout=120)
    text = log.read_text(encoding='utf8', errors='replace')
    failed = set(re.findall(r'^\[mod\] FAILED id=(\S+)', text, re.M))
    initialized = set(re.findall(r'^\[mod\] init id=(\S+)', text, re.M)) - failed
    for line in text.splitlines():
        if line.startswith(('[spawn-groups]', '[mod] FAILED', '[mod] summary')):
            print(line[:500], flush=True)
    root = 'friendsandfoes' in initialized
    entry = text.find('[mod] init id=friendsandfoes ' if root else '[mod] FAILED id=friendsandfoes ')
    observed = text.find('[spawn-groups] hives=11 states=264 crab=12 indexed=')
    print('strict root-init:', '1/1' if root else '0/1', flush=True)
    if (host.returncode or 'G1-OK' not in text or '[mod] compat-stub' in text or 'groups-check' not in initialized
            or 'AddCustomSpawnGroupMixin' not in text or '[spawn-groups] PASS vanilla=8 extra=2' not in text
            or failed - {'friendsandfoes'} or not re.search(r'^\[mod\] summary .* jar-errors=0 ', text, re.M)
            or not 0 <= entry < observed < text.find('[mod] init id=groups-check ')
            or (root and 'crab=12 indexed=264' not in text)
            or (args.require_root and not root)):
        raise SystemExit(f'failed: {log}')


if __name__ == '__main__':
    main()
