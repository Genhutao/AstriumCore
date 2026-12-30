package org.bukkit.generator.structure;

import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;

/** Registry entries and their worldgen types in the 1.21.11 data pack. */
public abstract class Structure implements Keyed {
    public static final Structure ANCIENT_CITY = entry("ancient_city", StructureType.JIGSAW);
    public static final Structure BASTION_REMNANT = entry("bastion_remnant", StructureType.JIGSAW);
    public static final Structure BURIED_TREASURE = entry("buried_treasure", StructureType.BURIED_TREASURE);
    public static final Structure DESERT_PYRAMID = entry("desert_pyramid", StructureType.DESERT_PYRAMID);
    public static final Structure END_CITY = entry("end_city", StructureType.END_CITY);
    public static final Structure FORTRESS = entry("fortress", StructureType.FORTRESS);
    public static final Structure IGLOO = entry("igloo", StructureType.IGLOO);
    public static final Structure JUNGLE_PYRAMID = entry("jungle_pyramid", StructureType.JUNGLE_TEMPLE);
    public static final Structure MANSION = entry("mansion", StructureType.WOODLAND_MANSION);
    public static final Structure MINESHAFT = entry("mineshaft", StructureType.MINESHAFT);
    public static final Structure MINESHAFT_MESA = entry("mineshaft_mesa", StructureType.MINESHAFT);
    public static final Structure MONUMENT = entry("monument", StructureType.OCEAN_MONUMENT);
    public static final Structure NETHER_FOSSIL = entry("nether_fossil", StructureType.NETHER_FOSSIL);
    public static final Structure OCEAN_RUIN_COLD = entry("ocean_ruin_cold", StructureType.OCEAN_RUIN);
    public static final Structure OCEAN_RUIN_WARM = entry("ocean_ruin_warm", StructureType.OCEAN_RUIN);
    public static final Structure PILLAGER_OUTPOST = entry("pillager_outpost", StructureType.JIGSAW);
    public static final Structure RUINED_PORTAL = entry("ruined_portal", StructureType.RUINED_PORTAL);
    public static final Structure RUINED_PORTAL_DESERT = entry("ruined_portal_desert", StructureType.RUINED_PORTAL);
    public static final Structure RUINED_PORTAL_JUNGLE = entry("ruined_portal_jungle", StructureType.RUINED_PORTAL);
    public static final Structure RUINED_PORTAL_MOUNTAIN = entry("ruined_portal_mountain", StructureType.RUINED_PORTAL);
    public static final Structure RUINED_PORTAL_NETHER = entry("ruined_portal_nether", StructureType.RUINED_PORTAL);
    public static final Structure RUINED_PORTAL_OCEAN = entry("ruined_portal_ocean", StructureType.RUINED_PORTAL);
    public static final Structure RUINED_PORTAL_SWAMP = entry("ruined_portal_swamp", StructureType.RUINED_PORTAL);
    public static final Structure SHIPWRECK = entry("shipwreck", StructureType.SHIPWRECK);
    public static final Structure SHIPWRECK_BEACHED = entry("shipwreck_beached", StructureType.SHIPWRECK);
    public static final Structure STRONGHOLD = entry("stronghold", StructureType.STRONGHOLD);
    public static final Structure SWAMP_HUT = entry("swamp_hut", StructureType.SWAMP_HUT);
    public static final Structure TRAIL_RUINS = entry("trail_ruins", StructureType.JIGSAW);
    public static final Structure TRIAL_CHAMBERS = entry("trial_chambers", StructureType.JIGSAW);
    public static final Structure VILLAGE_DESERT = entry("village_desert", StructureType.JIGSAW);
    public static final Structure VILLAGE_PLAINS = entry("village_plains", StructureType.JIGSAW);
    public static final Structure VILLAGE_SAVANNA = entry("village_savanna", StructureType.JIGSAW);
    public static final Structure VILLAGE_SNOWY = entry("village_snowy", StructureType.JIGSAW);
    public static final Structure VILLAGE_TAIGA = entry("village_taiga", StructureType.JIGSAW);

    public Structure() {}
    public abstract StructureType getStructureType();
    @Override public abstract NamespacedKey getKey();
    @Override public net.kyori.adventure.key.Key key() { return Keyed.super.key(); }

    private static Structure entry(String id, StructureType type) {
        NamespacedKey key = NamespacedKey.minecraft(id);
        return new Structure() {
            @Override public NamespacedKey getKey() { return key; }
            @Override public StructureType getStructureType() { return type; }
            @Override public String toString() { return key.toString(); }
        };
    }
}
