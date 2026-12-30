package org.bukkit.generator.structure;

import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;

public abstract class StructureType implements Keyed {
    public static final StructureType BURIED_TREASURE = type("buried_treasure");
    public static final StructureType DESERT_PYRAMID = type("desert_pyramid");
    public static final StructureType END_CITY = type("end_city");
    public static final StructureType FORTRESS = type("fortress");
    public static final StructureType IGLOO = type("igloo");
    public static final StructureType JIGSAW = type("jigsaw");
    public static final StructureType JUNGLE_TEMPLE = type("jungle_temple");
    public static final StructureType MINESHAFT = type("mineshaft");
    public static final StructureType NETHER_FOSSIL = type("nether_fossil");
    public static final StructureType OCEAN_MONUMENT = type("ocean_monument");
    public static final StructureType OCEAN_RUIN = type("ocean_ruin");
    public static final StructureType RUINED_PORTAL = type("ruined_portal");
    public static final StructureType SHIPWRECK = type("shipwreck");
    public static final StructureType STRONGHOLD = type("stronghold");
    public static final StructureType SWAMP_HUT = type("swamp_hut");
    public static final StructureType WOODLAND_MANSION = type("woodland_mansion");

    public StructureType() {}

    private static StructureType type(String id) {
        NamespacedKey key = NamespacedKey.minecraft(id);
        return new StructureType() {
            @Override public NamespacedKey getKey() { return key; }
            @Override public String toString() { return key.toString(); }
        };
    }
}
