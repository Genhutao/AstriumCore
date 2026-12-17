#!/usr/bin/env python3
"""Generate the static-field seeding plan for real shadow registry/constant classes.

Some generated shadow classes expose JVM `static` (often `static final` in the real
server) constant fields that mods read directly, e.g.:

  * Blocks (class_2246): 1100+ `public static Block field_xxxxx` (named AIR/STONE/...)
  * ToolMaterial (class_9886): WOOD/STONE/IRON/DIAMOND/GOLD/NETHERITE/COPPER
  * GameRuleCategory (class_5198): PLAYER/MOBS/SPAWNING/DROPS/UPDATES/CHAT/MISC

The generated tree leaves these fields null (the real values come from C++/registry
setup that has not been ported).  At class-definition time ShadowClassLoader reads this
plan and seeds **still-null non-final static fields** with real shadow objects:

  * block -> new net.minecraft.class_2248() with carrier blockIndex = BlockRegistry.findBlock(<NAMED>)
             (so Block.defaultBlockState() C++ handler returns the real state id)
  * tool  -> new net.minecraft.class_9886(tag, durability, speed, attack, enchant, tag)
  * grc   -> new net.minecraft.class_5198(new Identifier("minecraft", <named lower>))

Seeding is best-effort: unknown materials / missing classes / final fields are skipped,
and the original (null) failure remains visible.  Output TSV:
    <intermediary class>\\t<intermediary field>\\t<kind>\\t<NAMED>
"""
from __future__ import annotations

import pathlib
import re
import sys

TARGETS = {
    # named class -> (kind, required field descriptor prefix or None)
    "net/minecraft/world/level/block/Blocks": ("block", None),
    "net/minecraft/world/item/ToolMaterial": ("tool", None),
    "net/minecraft/world/level/gamerules/GameRuleCategory": ("grc", None),
    # Holder<Attribute> constants (graveyard builds List.of(Attributes.MAX_HEALTH, ...))
    "net/minecraft/world/entity/ai/attributes/Attributes": ("holder", None),
    # RegistryDataLoader static registry lists (fabric-registry-sync copies WORLDGEN_REGISTRIES)
    "net/minecraft/resources/RegistryDataLoader": ("list", "Ljava/util/List;"),
    # RegistrySynchronization static synced-registry set (fabric-registry-sync copies it)
    "net/minecraft/core/RegistrySynchronization": ("set", "Ljava/util/Set;"),
    # SoundEvents Holder<SoundEvent> constants (graveyard items use SoundEvents.X.value());
    # the holder is seeded with a real SoundEvent shell value.
    "net/minecraft/sounds/SoundEvents": ("holder_sound", None),
    # MobEffects / Potions Holder constants (artifacts AttackEffect Set.of(MobEffects.X,...));
    # holders are seeded with a real MobEffect / Potion shadow shell value.
    "net/minecraft/world/effect/MobEffects": ("holder_mobeffect", None),
    "net/minecraft/world/item/alchemy/Potions": ("holder_potion", None),
    # Instruments / JukeboxSongs Holder constants (artifacts, etc.)
    "net/minecraft/world/item/Instruments": ("holder_instrument", None),
    "net/minecraft/world/item/JukeboxSongs": ("holder_jukeboxsong", None),
    # Fabric command argument registry map (ArgumentTypeInfos.BY_CLASS)
    "net/minecraft/commands/synchronization/ArgumentTypeInfos": ("map", "Ljava/util/Map;"),
    # EntityDataSerializers now populates its own ordered table in <clinit> (tracked_plan.py).
    # DefaultAttributes builds populated suppliers in <clinit> (attribute_plan.py).
    # BuiltInRegistries.WRITABLE_REGISTRY (Fabric builtin registry accessor + mods register into it):
    # field type WritableRegistry (interface, official Ljz;) -> seeded with a real MappedRegistry shell.
    "net/minecraft/core/registries/BuiltInRegistries": ("shell", "Ljz;"),
    # BlockPos.ZERO (biomeswevegone BWGSandSet / worldgen helpers read it): origin pos shell.
    "net/minecraft/core/BlockPos": ("pos", None),
    # DispenserBlock uses a generated IdentityHashMap, shared by registration and reads.
    # MapColor / SoundType constants: Blocks.logProperties/woodProperties take them as arguments,
    # so a mod registering custom wood blocks (biomeswevegone) passes null unless they are seeded.
    "net/minecraft/world/level/material/MapColor": ("shell", None),
    "net/minecraft/world/level/block/SoundType": ("shell", None),
    # DecoratedPotPatterns.ITEM_TO_POT_TEXTURE: mods add their own sherd patterns to this map during
    # init (fishofthieves FOTDecoratedPotPatterns.putItemsToPotTexture). The real field is a mutable
    # Map populated by the vanilla <clinit>, which a shadow class never runs.
    "net/minecraft/world/level/block/entity/DecoratedPotPatterns": ("map", "Ljava/util/Map;"),
}

# Registries.* (class_7924): static ResourceKey<Registry<T>> constants.  Real values are
# ResourceKey("minecraft:root", "minecraft:<registry id>"); mapping extracted from the 1.21.11
# decompiled Registries.java into registries_fields.tsv (<NAMED field>\t<id path>).
REGISTRIES_FIELDS = {}
_reg_tsv = pathlib.Path(__file__).with_name("registries_fields.tsv")
if _reg_tsv.is_file():
    for _line in _reg_tsv.read_text(encoding="utf-8").splitlines():
        if not _line or _line.startswith("#"):
            continue
        _parts = _line.split("\t")
        if len(_parts) >= 2:
            REGISTRIES_FIELDS[_parts[0]] = _parts[1]

# Classes whose static constants are instances of a concrete shadow class (field type):
# Items.* (Item), EntityType.* (EntityType), ParticleTypes.* (ParticleType).  The plan emits
# kind "shell" + the intermediary class name to instantiate for each field.
# Classes whose static constants are ResourceKey<T> (registry id + name): Enchantments.*.
RESOURCEKEY_TARGETS = {
    "net/minecraft/world/item/enchantment/Enchantments": "enchantment",
    # EquipmentAssets.* ResourceKeys (frostiful FArmorMaterials does ResourceKey.create(ROOT_ID, id);
    # ROOT_ID is a registry key ResourceKey("minecraft:root","minecraft:equipment_asset")).
    "net/minecraft/world/item/equipment/EquipmentAssets": "equipment_asset",
}

SHELL_TARGETS = {
    # Style.EMPTY (network chat formatting): mods call Style.EMPTY.withBold(...) during their
    # static init (frostiful TextStyles.<clinit>); the field must hold a real Style shell.
    "net/minecraft/network/chat/Style",
    "net/minecraft/world/item/Items",
    "net/minecraft/world/entity/EntityType",
    # Entity-AI constant holders: biomeswevegone's PumpkinWarden builds
    # ImmutableList.of(MemoryModuleType.*), sensors, activities and POI types during <clinit>.
    "net/minecraft/world/entity/ai/memory/MemoryModuleType",
    "net/minecraft/world/entity/ai/sensing/SensorType",
    "net/minecraft/world/entity/schedule/Activity",
    "net/minecraft/world/entity/ai/village/poi/PoiType",
    "net/minecraft/core/particles/ParticleTypes",
}

# *Tags classes: static TagKey constants; value = "<registry path>|<NAMED field>" so
# ShadowClassLoader can build a real TagKey(ResourceKey("minecraft:<path>"), Identifier("minecraft:<name>")).
TAG_REGISTRIES = {
    "BlockTags": "block", "ItemTags": "item", "EntityTypeTags": "entity_type",
    "FluidTags": "fluid", "GameEventTags": "game_event", "BiomeTags": "worldgen/biome",
    "StructureTags": "worldgen/structure", "DamageTypeTags": "damage_type",
    "EnchantmentTags": "enchantment", "InstrumentTags": "instrument",
    "PaintingVariantTags": "painting_variant", "BannerPatternTags": "banner_pattern",
    "PoiTypeTags": "point_of_interest_type", "DialogTags": "dialog",
    "TimelineTags": "timeline",
    "FlatLevelGeneratorPresetTags": "worldgen/flat_level_generator_preset",
    "WorldPresetTags": "worldgen/world_preset",
}


def vanilla_values(tiny_path, jar_path):
    """Extract the server's literal registrations, not guessed names from the tiny fields.

    SoundEvents uses both SoundEvent and Reference<SoundEvent> plus two collections.
    Attributes contains 35 registered RangedAttributes, in numeric registration order.
    Reject unfamiliar instruction layouts rather than emitting plausible but wrong IDs.
    """
    import zipfile
    from ctor_plan import cp_class, cp_member, insn_len, parse_class, parse_code, parse_tiny

    classes, fields = parse_tiny(tiny_path)
    owners = {v: k for k, v in classes.items()}
    mapped = {(owner, name): inter for owner, ff in fields.items() for _, name, inter, _ in ff}

    def assignments(c):
        cp = c['cp']
        (body,) = (body for name, _, _, body in c['methods'] if name == '<clinit>')
        code = parse_code(body)
        seq, pc = [], 0
        while pc < len(code):
            op = code[pc]
            size = insn_len(code, pc)
            index = int.from_bytes(code[pc + 1:pc + size], 'big')
            pc += size
            if op in (0x12, 0x13, 0x14):
                kind, value = cp[index]
                seq.append((kind, cp[value] if kind == 'str' else value))
            elif op == 0x10:
                seq.append(('byte', index))
            elif op in (0x0e, 0x0f):
                seq.append(('double', float(op - 0x0e)))
            elif op == 0xbb:
                cls = cp_class(cp, index)
                seq.append(('new', classes.get(cls, cls)))
            elif op == 0xb3:
                name, desc = cp_member(cp, index)
                yield mapped[tuple(name.split('.'))], desc, seq
                seq = []
            elif op == 0xb2:
                name, _ = cp_member(cp, index)
                seq.append(('getstatic', mapped[tuple(name.split('.'))]))
            elif op in (0xb6, 0xb7, 0xb8):
                _, desc = cp_member(cp, index)
                seq.append((op, desc))
            else:
                seq.append((op, None))

    with zipfile.ZipFile(jar_path) as jar:
        # Items.<clinit> calls registerSpawnEgg(EntityType) for each real egg. Validate
        # both owners and names; do not invent an egg for every entity in the registry.
        items = owners['net/minecraft/class_1802']
        entities = owners['net/minecraft/class_1299']
        item_class = parse_class(jar.read(items + '.class'))
        cp = item_class['cp']
        (body,) = (body for name, _, _, body in item_class['methods'] if name == '<clinit>')
        code = parse_code(body)
        egg_sig = '(L' + entities + ';)L' + owners['net/minecraft/class_1792'] + ';'
        (register,) = (p[3] for line in pathlib.Path(tiny_path).read_text(encoding='utf-8').splitlines()
                       if len(p := line.split('\t')) == 6 and p[1] == 'm' and p[2] == egg_sig
                       and p[5] == 'registerSpawnEgg')
        names = {(owner, off): named for owner in (items, entities) for _, off, _, named in fields[owner]}
        pc, prev, prev2 = 0, None, None
        while pc < len(code):
            op = code[pc]
            member = cp_member(cp, int.from_bytes(code[pc+1:pc+3], 'big')) if op in (0xb2, 0xb3, 0xb8) else None
            if prev == (0xb8, (items + '.' + register, egg_sig)):
                if not prev2 or prev2[0] != 0xb2 or op != 0xb3:
                    raise ValueError('unexpected spawn egg registration instruction sequence')
                source = tuple(prev2[1][0].split('.'))
                target = tuple(member[0].split('.'))
                if (source[0] != entities or target[0] != items or names[target] != names[source] + '_SPAWN_EGG'
                        or prev2[1][1] != 'L' + entities + ';' or member[1] != egg_sig.split(')')[1]):
                    raise ValueError(f'unexpected spawn egg binding: {source} -> {target}')
                yield classes[items], mapped[target], 'spawn_egg', names[target].lower() + '|' + mapped[source]
            prev2, prev = prev, (op, member)
            pc += insn_len(code, pc)

        # The loot paths include subdirectories and cannot be inferred from constant
        # names. Both dye maps register 16 additional keys in the same live set.
        key_type = 'L' + owners['net/minecraft/class_5321'] + ';'
        for target, kind in (('net/minecraft/class_39', 'loot_location'),
                             ('net/minecraft/class_3852', 'profession_key')):
            for field, desc, seq in assignments(parse_class(jar.read(owners[target] + '.class'))):
                dye = kind == 'loot_location' and desc == 'Ljava/util/Map;'
                if desc != key_type and not dye:
                    continue
                if len(seq) != 2 or seq[0][0] != 'str' or seq[1] != (0xb8, '(Ljava/lang/String;)' + desc):
                    raise ValueError(f'unsupported {target} key {field}: {seq}')
                yield target, field, 'loot_dye' if dye else kind, seq[0][1]

        sound = 'net/minecraft/class_3417'
        attr = 'net/minecraft/class_5134'
        ref = 'L' + owners['net/minecraft/class_6880$class_6883'] + ';'
        descs = {'L' + owners['net/minecraft/class_3414'] + ';': 'sound',
                 'L' + owners['net/minecraft/class_6880'] + ';': 'sound_ref', ref: 'sound_ref'}
        for field, desc, seq in assignments(parse_class(jar.read(owners[sound] + '.class'))):
            if desc not in descs:  # goat horns and wolf sound variants are collections, not fields of T
                continue
            result = ref if descs[desc] == 'sound_ref' else desc
            if len(seq) != 2 or seq[0][0] != 'str' or seq[1] != (0xb8, '(Ljava/lang/String;)' + result):
                raise ValueError(f'unsupported sound registration {field}: {seq}')
            yield sound, field, descs[desc], seq[0][1]

        event = 'net/minecraft/class_5712'
        for field, desc, seq in assignments(parse_class(jar.read(owners[event] + '.class'))):
            if desc != ref:
                continue
            explicit = len(seq) == 3 and seq[1][0] == 'byte'
            signature = '(Ljava/lang/String;' + ('I' if explicit else '') + ')' + ref
            if len(seq) != 2 + int(explicit) or seq[0][0] != 'str' or seq[-1] != (0xb8, signature):
                raise ValueError(f'unsupported game event {field}: {seq}')
            radius = seq[1][1] if explicit else 16
            yield event, field, 'game_event', f'{seq[0][1]}|{radius}'

        components = 'net/minecraft/class_9334'
        component = 'L' + owners['net/minecraft/class_9331'] + ';'
        for field, desc, seq in assignments(parse_class(jar.read(owners[components] + '.class'))):
            if desc != component:
                continue
            # Each builder is an invokedynamic UnaryOperator. IDs are not derivable
            # from field names (e.g. the last registration is "shulker/color").
            signature = '(Ljava/lang/String;Ljava/util/function/UnaryOperator;)' + component
            if len(seq) != 3 or seq[0][0] != 'str' or seq[1:] != [(0xba, None), (0xb8, signature)]:
                raise ValueError(f'unsupported data component {field}: {seq}')
            yield components, field, 'component_type', seq[0][1]

        base = 'L' + owners['net/minecraft/class_1320'] + ';'
        mood = 'L' + owners['net/minecraft/class_1320$class_9764'] + ';'
        for field, desc, seq in assignments(parse_class(jar.read(owners[attr] + '.class'))):
            if ([op for op, _ in seq[:8]] != ['str', 'new', 0x59, 'str', 'double', 'double', 'double', 0xb7]
                    or seq[1][1] != 'net/minecraft/class_1329' or seq[7][1] != '(Ljava/lang/String;DDD)V'
                    or seq[-1] != (0xb8, '(Ljava/lang/String;' + base + ')' + desc)):
                raise ValueError(f'unsupported attribute registration {field}: {seq}')
            setters = seq[8:-1]
            sync = setters[:2] == [(0x04, None), (0xb6, '(Z)' + base)]
            if sync:
                setters = setters[2:]
            sentiment = 'field_51885'  # Attribute.Sentiment.POSITIVE
            if setters:
                if len(setters) != 2 or setters[0][0] != 'getstatic' or setters[1] != (0xb6, '(' + mood + ')' + base):
                    raise ValueError(f'unsupported attribute flags {field}: {setters}')
                sentiment = setters[0][1]
            args = [seq[i][1] for i in (0, 3, 4, 5, 6)] + [int(sync), sentiment]
            yield attr, field, 'ranged_attribute', '|'.join(map(str, args))


def main() -> int:
    if len(sys.argv) not in (3, 4):
        raise SystemExit("usage: static_seed_plan.py <merged-tiny> <out.tsv> [server.jar]")
    tiny_path, out_path = sys.argv[1], sys.argv[2]
    cur_inter = None
    kind = None
    want_desc = None
    tag_registry = None
    rk_registry = None
    rows = []
    official_to_inter = {}
    raw_lines = pathlib.Path(tiny_path).read_text(encoding="utf-8").splitlines()
    for line in raw_lines:
        p = line.split("\t")
        if len(p) >= 4 and p[0] == "c":
            official_to_inter[p[1]] = p[2]
    official_tagkey = None
    official_resourcekey = None
    for off, inter_cls in official_to_inter.items():
        if inter_cls == "net/minecraft/class_6862":
            official_tagkey = off
        if inter_cls == "net/minecraft/class_5321":
            official_resourcekey = off
    for line in raw_lines:
        p = line.split("\t")
        if len(p) >= 4 and p[0] == "c":
            # tiny v2 class line: c <official> <intermediary> <named>
            cur_inter = p[2]
            spec = TARGETS.get(p[3])
            kind = spec[0] if spec else None
            want_desc = spec[1] if spec else None
            tag_registry = None
            rk_registry = RESOURCEKEY_TARGETS.get(p[3])
            if rk_registry is not None:
                kind = "resourcekey"
                want_desc = None
            elif p[3] in SHELL_TARGETS:
                kind = "shell"
                want_desc = None
            elif p[3].startswith("net/minecraft/tags/") and p[3].split("/")[-1] in TAG_REGISTRIES:
                kind = "tagkey"
                want_desc = None
                tag_registry = TAG_REGISTRIES[p[3].split("/")[-1]]
            if p[3] == "net/minecraft/core/registries/Registries":
                kind = "registrykey"
                want_desc = None
        elif len(p) >= 6 and p[0] == "" and p[1] == "f" and cur_inter is not None and kind is not None:
            desc, inter_field, named = p[2], p[4], p[5]
            # only real constant fields (skip record components / obfuscated leftovers)
            if not re.match(r"^[A-Z][A-Z0-9_]*$", named):
                continue
            if want_desc is not None and not desc.startswith(want_desc):
                continue
            if kind == "shell":
                if not (desc.startswith("L") and desc.endswith(";")):
                    continue
                inter_off = desc[1:-1]
                inter_cls = official_to_inter.get(inter_off)
                if inter_cls is None:
                    continue
                if cur_inter == "net/minecraft/class_1299":
                    # EntityType constants: keep the constant name so the runtime can build the
                    # real default loot table Optional<ResourceKey<LootTable>> (entities/<name>).
                    rows.append((cur_inter, inter_field, "entity_type", named))
                    continue
                rows.append((cur_inter, inter_field, "shell", inter_cls.replace("/", ".")))
                continue
            if kind == "tagkey":
                if official_tagkey is None or desc != "L" + official_tagkey + ";":
                    continue
                rows.append((cur_inter, inter_field, "tagkey", tag_registry + "|" + named))
                continue
            if kind == "resourcekey":
                if desc == "Ljava/util/Map;":
                    # mixed ResourceKey + Map constant class (EquipmentAssets CARPETS/HARNESSES)
                    rows.append((cur_inter, inter_field, "map", named))
                    continue
                if official_resourcekey is None or desc != "L" + official_resourcekey + ";":
                    continue
                rows.append((cur_inter, inter_field, "resourcekey", rk_registry + "|" + named))
                continue
            if kind == "registrykey":
                if official_resourcekey is None or desc != "L" + official_resourcekey + ";":
                    continue
                rid = REGISTRIES_FIELDS.get(named)
                if rid is None:
                    continue
                rows.append((cur_inter, inter_field, "registrykey", "minecraft:" + rid))
                continue
            if kind == "pos":
                if named != "ZERO":
                    continue
                rows.append((cur_inter, inter_field, "pos", "0,0,0"))
                continue
            rows.append((cur_inter, inter_field, kind, named))
    if len(sys.argv) == 4:
        rows = [r for r in rows if r[2] not in ('holder', 'holder_sound')]
        registrations = list(vanilla_values(tiny_path, sys.argv[3]))
        for kinds, expected in ((('sound', 'sound_ref'), 1788), (('ranged_attribute',), 35),
                                (('game_event',), 60), (('component_type',), 104), (('spawn_egg',), 87),
                                (('profession_key',), 15), (('loot_location',), 117), (('loot_dye',), 2)):
            group = [(field, data.split('|')[0]) for _, field, kind, data in registrations if kind in kinds]
            if (len(group) != expected or len({f for f, _ in group}) != expected
                    or len({path for _, path in group}) != expected):
                raise ValueError(f'incomplete or duplicate 1.21.11 {kinds} registrations: {len(group)}')
        eggs = {(owner, field) for owner, field, kind, _ in registrations if kind == 'spawn_egg'}
        rows = [r for r in rows if r[:2] not in eggs]
        rows.extend(registrations)
        # Only after all component type fields are bound: COMMON_ITEM_COMPONENTS
        # refers to ten of them and uses the default values of their value classes.
        rows.append(('net/minecraft/class_9334', 'field_49627', 'common_components', 'COMMON_ITEM_COMPONENTS'))
    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("# generated by tools/codegen/gen-nms/static_seed_plan.py -- do not edit\n")
        for inter_cls, inter_field, k, named in rows:
            fh.write("%s\t%s\t%s\t%s\n" % (inter_cls, inter_field, k, named))
    by_kind = {}
    for _, _, k, _ in rows:
        by_kind[k] = by_kind.get(k, 0) + 1
    print("static-seed-plan: fields=%d %s out=%s" % (len(rows), by_kind, out_path))
    return 0


if __name__ == "__main__":
    sys.exit(main())
