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
    # EntityDataSerializers static serializers + CrudeIncrementalIntIdentityHashBiMap (Fabric
    # tracked-data registry accessor reads them); DefaultAttributes SUPPLIERS map.
    "net/minecraft/network/syncher/EntityDataSerializers": ("shell", None),
    "net/minecraft/world/entity/ai/attributes/DefaultAttributes": ("map", "Ljava/util/Map;"),
    # BuiltInRegistries.WRITABLE_REGISTRY (Fabric builtin registry accessor + mods register into it):
    # field type WritableRegistry (interface, official Ljz;) -> seeded with a real MappedRegistry shell.
    "net/minecraft/core/registries/BuiltInRegistries": ("shell", "Ljz;"),
    # BlockPos.ZERO (biomeswevegone BWGSandSet / worldgen helpers read it): origin pos shell.
    "net/minecraft/core/BlockPos": ("pos", None),
    # DispenserBlock.DISPENSER_REGISTRY (fish-of-thieves reads it and calls registerBehavior):
    # seed a real mutable Map (IdentityHashMap/HashMap) so Map.get/put never NPE.
    "net/minecraft/world/level/block/DispenserBlock": ("map", "Ljava/util/Map;"),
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
    "net/minecraft/world/item/Items",
    "net/minecraft/world/entity/EntityType",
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


def main() -> int:
    if len(sys.argv) != 3:
        raise SystemExit("usage: static_seed_plan.py <merged-tiny> <out.tsv>")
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
