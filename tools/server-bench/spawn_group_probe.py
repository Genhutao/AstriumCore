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
    static class_2960 key(String path) {
        return class_2960.method_60654("friendsandfoes:" + path);
    }
    static void effects() throws Exception {
        var config = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                java.nio.file.Path.of("config", "friendsandfoes.json"))).getAsJsonObject();
        int amount = config.get("reachingStatusEffectModifier").getAsInt();
        int secondsReach = config.get("crabPotionOfReachingDuration").getAsInt();
        int secondsGlide = config.get("penguinPotionOfGlidingDuration").getAsInt();
        var seen = new java.util.HashSet<class_1291>();
        for (String name : new String[]{"reach", "glide", "penguins_glide"}) {
            var holder = (class_6880)class_7923.field_41174.method_10223(key(name)).orElseThrow();
            var effect = (class_1291)holder.comp_349();
            boolean reach = name.equals("reach");
            require(seen.add(effect) && effect.method_5573() && effect.method_18792() == class_4081.field_18271
                    && effect.method_5556() == (reach ? 16685131 : 7624580), "effect " + name);
            if (name.equals("penguins_glide")) continue;
            if (reach) for (int level = 0; level < 2; ++level) {
                var mods = new java.util.HashMap<Object, Object>();
                effect.method_55650(level, mods::put);
                var modifier = (class_1322)mods.get(class_5134.field_47758);
                require(mods.size() == 1 && modifier != null && modifier.method_60718(key("effect.reach"))
                        && modifier.comp_2449() == amount * (level + 1) && modifier.comp_2450() == class_1322.class_1323.field_6328,
                        "reach modifier level " + level);
            }
            int seconds = reach ? secondsReach : secondsGlide;
            String base = reach ? "reaching" : "gliding";
            for (String prefix : new String[]{"", "long_", "strong_"}) {
                var id = key(prefix + base);
                var potion = (class_1842)class_7923.field_41179.method_17966(id).orElseThrow();
                require(base.equals(potion.method_63990()) && potion.method_8049().size() == 1 && !potion.method_8050(), "potion " + id);
                var instance = (class_1293)potion.method_8049().get(0);
                // FriendsAndFoesPotions uses a different multiplier for long gliding, truncating before ticks.
                int duration = switch (prefix) {
                    case "strong_" -> seconds / 2;
                    case "long_" -> reach ? seconds * 2 : (int)(seconds * 2.66666666667D);
                    default -> seconds;
                };
                require(instance.method_5579().comp_349() == effect && instance.method_5584() == duration * 20
                        && instance.method_5578() == (prefix.equals("strong_") ? 1 : 0) && !instance.method_5591()
                        && instance.method_5581() && instance.method_5592(), "potion instance " + id);
            }
        }
        System.out.println("[spawn-groups] effects=3 potions=6 reach=" + amount + "/" + (amount*2)
                + " seconds=" + secondsReach + "/" + secondsGlide);
    }
    static void attributes() {
        var suppliers = new java.util.HashSet<class_5132>();
        for (String name : new String[]{"barnacle", "crab", "glare", "iceologer", "illusioner", "mauler", "moobloom",
                "penguin", "rascal", "tuff_golem", "wildfire"}) {
            var type = (class_1299)class_7923.field_41177.method_17966(key(name)).orElseThrow();
            var egg = (class_1826)class_7923.field_41178.method_17966(key(name + "_spawn_egg")).orElseThrow();
            var stack = new class_1799(egg);
            require(egg.method_8015(stack) == type && egg.method_8018(stack, type) && egg == class_1826.method_8019(type)
                    && egg.method_57347().method_58694(class_9334.field_54199).equals(key(name + "_spawn_egg"))
                    && stack.method_7914() == 64, "egg registration or prototype " + name);
            var a = class_5135.method_26873(type);
            require(a != null && class_5135.method_26875(type) && suppliers.add(a) && a.method_26862(class_5134.field_23716) > 0,
                    "missing registered supplier " + name);
            if (name.equals("crab")) require(a.field_23713.size() == 23 && a.method_26864(class_5134.field_23716) == 12.0
                    && a.method_26864(class_5134.field_23719) == (double)0.225F && a.method_26864(class_5134.field_23721) == 2.0
                    && a.method_26864(class_5134.field_47761) == 0 && a.method_26864(class_5134.field_52450) == 10
                    && a.method_26864(class_5134.field_23717) == 16, "crab inherited and overridden values");
        }
        var ice = (class_1299)class_7923.field_41177.method_17966(key("ice_chunk")).orElseThrow();
        require(!class_5135.method_26875(ice) && class_5135.field_23730.size() == 103, "nonliving chunk or vanilla suppliers");
        require(class_1826.method_8019(ice) == null && class_1826.field_8914.size() == 98
                && class_1826.method_8019(class_1299.field_6093) == class_1802.field_8493, "egg baseline");
        require(com.faboslav.friendsandfoes.common.mixin.SpawnEggItemAccessor.friendsandfoes$getSpawnEggs()
                == class_1826.getField_8914(), "original BY_ID accessor");
        System.out.println("[spawn-groups] eggs=87+11 accessor=live ice=absent");
        var map = new class_5131(class_5135.method_26873(class_1299.field_6097));
        var effect = (class_1291)class_7923.field_41174.method_17966(key("reach")).orElseThrow();
        var range = class_5134.field_47758;
        require(map.method_26852(range) == 4.5, "vanilla player reach");
        effect.method_5555(map, 0);
        require(map.method_26852(range) == 5.5, "normal reach");
        effect.method_5555(map, 1);
        require(map.method_26852(range) == 6.5 && map.method_45329(range).method_61435().size() == 1, "strong reach");
        effect.method_5562(map);
        require(map.method_26852(range) == 4.5 && map.method_45329(range).method_6195().isEmpty(), "restored reach");
        System.out.println("[spawn-groups] attributes=92+11 crab=23 ice=0 reach=4.5/5.5/6.5/4.5");
    }
    static void beaconAndGifts() throws Exception {
        var reach = (class_6880)class_7923.field_41174.method_10223(key("reach")).orElseThrow();
        var tiers = class_2580.field_11801;
        var valid = class_2580.field_11798;
        require(tiers == class_2580.getField_11801() && tiers.equals(java.util.List.of(
                java.util.List.of(class_1294.field_5904, class_1294.field_5917, reach),
                java.util.List.of(class_1294.field_5907, class_1294.field_5913),
                java.util.List.of(class_1294.field_5910), java.util.List.of(class_1294.field_5924))), "beacon tiers");
        require(valid == class_2580.getField_11798() && valid.size() == 7 && class_2580.method_53251(reach) == reach
                && class_2580.method_53251((class_6880)class_7923.field_41174.method_10223(key("glide")).orElseThrow()) == null,
                "beacon whitelist");
        // Reflection exercises the interface's own bytecode, not just rewritten invokestatic callers.
        var mixins = "com.faboslav.friendsandfoes.common.mixin.";
        require(Class.forName(mixins + "BeaconBlockEntityAccessor").getMethod("friendsandfoes$getValidEffects").invoke(null) == valid
                && Class.forName(mixins + "SpawnEggItemAccessor").getMethod("friendsandfoes$getSpawnEggs").invoke(null) == class_1826.field_8914,
                "static bridge bodies");
        var gifts = class_4243.field_18984;
        var loot = (class_5321)gifts.get(class_5321.method_29179(class_7924.field_41234, key("beekeeper")));
        require(gifts == class_4243.getField_18984() && gifts.size() == 14 && gifts.get(class_3852.field_17056) == class_39.field_19066
                && loot != null && loot.method_29177().equals(key("gameplay/hero_of_the_village/beekeeper_gift")), "beekeeper gift");
        System.out.println("[spawn-groups] beacon=3/2/1/1 valid=7 gifts=13+1");
    }
    static void profession() {
        var job = (class_3852)class_7923.field_41195.method_17966(key("beekeeper")).orElseThrow();
        require(job.comp_818() != null && job.comp_818() == job.getComp_818() && job.comp_819() != null && job.comp_820() != null
                && job.comp_819() == job.getComp_819() && job.comp_820() == job.getComp_820() && job.comp_819() != job.comp_820()
                && job.comp_821().equals(java.util.Set.of(class_1802.field_20414)) && job.comp_822().isEmpty()
                && job.comp_823() != null && job.comp_823() == job.getComp_823(), "profession values");
        System.out.println("[spawn-groups] profession=beekeeper requested=honeycomb secondary=0");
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
        effects();
        profession();
        beaconAndGifts();
        attributes();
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
            or '[spawn-groups] effects=3 potions=6 reach=1/2 seconds=180/180' not in text
            or '[spawn-groups] attributes=92+11 crab=23 ice=0 reach=4.5/5.5/6.5/4.5' not in text
            or '[spawn-groups] beacon=3/2/1/1 valid=7 gifts=13+1' not in text
            or 'transform net/minecraft/class_1826 <- com.faboslav.friendsandfoes.common.mixin.SpawnEggItemAccessor' not in text
            or '[spawn-groups] eggs=87+11 accessor=live ice=absent' not in text
            or '[spawn-groups] profession=beekeeper requested=honeycomb secondary=0' not in text
            or not 0 <= entry < observed < text.find('[mod] init id=groups-check ')
            or (root and 'crab=12 indexed=264' not in text)
            or (args.require_root and not root)):
        raise SystemExit(f'failed: {log}')


if __name__ == '__main__':
    main()
