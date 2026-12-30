package org.bukkit;

import org.bukkit.map.MapCursor;

import java.util.LinkedHashMap;
import java.util.Map;

/** Legacy explorer map categories. Modern structure types have a separate registry. */
@Deprecated
public final class StructureType implements Keyed {
    private static final Map<String, StructureType> TYPES = new LinkedHashMap<>();

    public static final StructureType MINESHAFT = register("mineshaft", MapCursor.Type.RED_X);
    public static final StructureType VILLAGE = register("village", MapCursor.Type.MANSION);
    public static final StructureType NETHER_FORTRESS = register("fortress", MapCursor.Type.RED_X);
    public static final StructureType STRONGHOLD = register("stronghold", MapCursor.Type.MANSION);
    public static final StructureType JUNGLE_PYRAMID = register("jungle_pyramid", MapCursor.Type.RED_X);
    public static final StructureType OCEAN_RUIN = register("ocean_ruin", MapCursor.Type.MONUMENT);
    public static final StructureType DESERT_PYRAMID = register("desert_pyramid", MapCursor.Type.RED_X);
    public static final StructureType IGLOO = register("igloo", MapCursor.Type.RED_X);
    public static final StructureType SWAMP_HUT = register("swamp_hut", MapCursor.Type.RED_X);
    public static final StructureType OCEAN_MONUMENT = register("monument", MapCursor.Type.MONUMENT);
    public static final StructureType END_CITY = register("end_city", MapCursor.Type.RED_X);
    public static final StructureType WOODLAND_MANSION = register("mansion", MapCursor.Type.MANSION);
    public static final StructureType BURIED_TREASURE = register("buried_treasure", MapCursor.Type.RED_X);
    public static final StructureType SHIPWRECK = register("shipwreck", MapCursor.Type.RED_X);
    public static final StructureType PILLAGER_OUTPOST = register("pillager_outpost", MapCursor.Type.RED_X);
    public static final StructureType NETHER_FOSSIL = register("nether_fossil", MapCursor.Type.RED_X);
    public static final StructureType RUINED_PORTAL = register("ruined_portal", MapCursor.Type.RED_X);
    public static final StructureType BASTION_REMNANT = register("bastion_remnant", MapCursor.Type.RED_X);

    private final NamespacedKey key;
    private final MapCursor.Type icon;

    private StructureType(String name, MapCursor.Type icon) {
        this.key = NamespacedKey.minecraft(name);
        this.icon = icon;
    }

    private static StructureType register(String name, MapCursor.Type icon) {
        var type = new StructureType(name, icon);
        TYPES.put(name, type);
        return type;
    }

    public static Map<String, StructureType> getStructureTypes() { return Map.copyOf(TYPES); }
    public String getName() { return key.getKey(); }
    @Override public NamespacedKey getKey() { return key; }
    public MapCursor.Type getMapIcon() { return icon; }
    @Override public int hashCode() { return 71 * (71 * 7 + key.hashCode()) + icon.hashCode(); }
    @Override public boolean equals(Object other) {
        return this == other || other instanceof StructureType t && key.equals(t.key) && icon == t.icon;
    }
    @Override public String toString() { return "StructureType{key=" + key + ", cursor=" + icon + "}"; }
}
