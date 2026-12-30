package org.bukkit;

import java.util.HashMap;
import java.util.Map;

/**
 * Protocol 774 level events. Retired constants remain addressable by their
 * historical enum name, but cannot shadow a live event with the same ID.
 * See tools/server-bench/WorldEffectCodecFixture.java for the API metadata check.
 */
public enum Effect {
    CLICK2(1000, Type.SOUND),
    CLICK1(1001, Type.SOUND),
    BOW_FIRE(1002, Type.SOUND),
    DOOR_TOGGLE(1006, Type.SOUND, null, false),
    IRON_DOOR_TOGGLE(1005, Type.SOUND, null, false),
    TRAPDOOR_TOGGLE(1007, Type.SOUND, null, false),
    IRON_TRAPDOOR_TOGGLE(1037, Type.SOUND, null, false),
    FENCE_GATE_TOGGLE(1008, Type.SOUND, null, false),
    DOOR_CLOSE(1012, Type.SOUND, null, false),
    IRON_DOOR_CLOSE(1011, Type.SOUND, null, false),
    TRAPDOOR_CLOSE(1013, Type.SOUND, null, false),
    IRON_TRAPDOOR_CLOSE(1036, Type.SOUND, null, false),
    FENCE_GATE_CLOSE(1014, Type.SOUND, null, false),
    EXTINGUISH(1009, Type.SOUND),
    RECORD_PLAY(1010, Type.SOUND, org.bukkit.Material.class),
    GHAST_SHRIEK(1015, Type.SOUND),
    GHAST_SHOOT(1016, Type.SOUND),
    BLAZE_SHOOT(1018, Type.SOUND),
    ZOMBIE_CHEW_WOODEN_DOOR(1019, Type.SOUND),
    ZOMBIE_CHEW_IRON_DOOR(1020, Type.SOUND),
    ZOMBIE_DESTROY_DOOR(1021, Type.SOUND),
    SMOKE(2000, Type.VISUAL, org.bukkit.block.BlockFace.class),
    STEP_SOUND(2001, Type.SOUND, org.bukkit.block.data.BlockData.class),
    POTION_BREAK(2002, Type.VISUAL, org.bukkit.Color.class),
    INSTANT_POTION_BREAK(2007, Type.VISUAL, org.bukkit.Color.class),
    ENDER_SIGNAL(2003, Type.VISUAL),
    MOBSPAWNER_FLAMES(2004, Type.VISUAL),
    BREWING_STAND_BREW(1035, Type.SOUND),
    CHORUS_FLOWER_GROW(1033, Type.SOUND),
    CHORUS_FLOWER_DEATH(1034, Type.SOUND),
    PORTAL_TRAVEL(1032, Type.SOUND),
    ENDEREYE_LAUNCH(1003, Type.SOUND, null, false),
    FIREWORK_SHOOT(1004, Type.SOUND),
    VILLAGER_PLANT_GROW(2005, Type.VISUAL, Integer.class, false),
    DRAGON_BREATH(2006, Type.VISUAL),
    ANVIL_BREAK(1029, Type.SOUND),
    ANVIL_USE(1030, Type.SOUND),
    ANVIL_LAND(1031, Type.SOUND),
    ENDERDRAGON_SHOOT(1017, Type.SOUND),
    WITHER_BREAK_BLOCK(1022, Type.SOUND),
    WITHER_SHOOT(1024, Type.SOUND),
    ZOMBIE_INFECT(1026, Type.SOUND),
    ZOMBIE_CONVERTED_VILLAGER(1027, Type.SOUND),
    BAT_TAKEOFF(1025, Type.SOUND),
    END_GATEWAY_SPAWN(3000, Type.VISUAL),
    ENDERDRAGON_GROWL(3001, Type.SOUND),
    PHANTOM_BITE(1039, Type.SOUND),
    ZOMBIE_CONVERTED_TO_DROWNED(1040, Type.SOUND),
    HUSK_CONVERTED_TO_ZOMBIE(1041, Type.SOUND),
    GRINDSTONE_USE(1042, Type.SOUND),
    BOOK_PAGE_TURN(1043, Type.SOUND),
    SMITHING_TABLE_USE(1044, Type.SOUND),
    POINTED_DRIPSTONE_LAND(1045, Type.SOUND),
    POINTED_DRIPSTONE_DRIP_LAVA_INTO_CAULDRON(1046, Type.SOUND),
    POINTED_DRIPSTONE_DRIP_WATER_INTO_CAULDRON(1047, Type.SOUND),
    SKELETON_CONVERTED_TO_STRAY(1048, Type.SOUND),
    COMPOSTER_FILL_ATTEMPT(1500, Type.VISUAL, Boolean.class),
    LAVA_INTERACT(1501, Type.VISUAL),
    REDSTONE_TORCH_BURNOUT(1502, Type.VISUAL),
    END_PORTAL_FRAME_FILL(1503, Type.VISUAL),
    DRIPPING_DRIPSTONE(1504, Type.VISUAL),
    BONE_MEAL_USE(1505, Type.VISUAL, Integer.class),
    ENDER_DRAGON_DESTROY_BLOCK(2008, Type.VISUAL),
    SPONGE_DRY(2009, Type.VISUAL),
    ELECTRIC_SPARK(3002, Type.VISUAL, org.bukkit.Axis.class),
    COPPER_WAX_ON(3003, Type.VISUAL),
    COPPER_WAX_OFF(3004, Type.VISUAL),
    OXIDISED_COPPER_SCRAPE(3005, Type.VISUAL),
    WITHER_SPAWNED(1023, Type.SOUND),
    ENDER_DRAGON_DEATH(1028, Type.SOUND),
    END_PORTAL_CREATED_IN_OVERWORLD(1038, Type.SOUND),
    SOUND_STOP_JUKEBOX_SONG(1011, Type.SOUND),
    CRAFTER_CRAFT(1049, Type.SOUND),
    CRAFTER_FAIL(1050, Type.SOUND),
    SHOOT_WHITE_SMOKE(2010, Type.VISUAL, org.bukkit.block.BlockFace.class),
    BEE_GROWTH(2011, Type.VISUAL, Integer.class),
    TURTLE_EGG_PLACEMENT(2012, Type.VISUAL, Integer.class),
    SMASH_ATTACK(2013, Type.VISUAL, Integer.class),
    PARTICLES_SCULK_CHARGE(3006, Type.VISUAL, Integer.class),
    PARTICLES_SCULK_SHRIEK(3007, Type.SOUND),
    PARTICLES_AND_SOUND_BRUSH_BLOCK_COMPLETE(3008, Type.VISUAL, org.bukkit.block.data.BlockData.class),
    PARTICLES_EGG_CRACK(3009, Type.VISUAL),
    GUST_DUST(3010, Type.VISUAL, null, false),
    TRIAL_SPAWNER_SPAWN(3011, Type.VISUAL, Boolean.class),
    TRIAL_SPAWNER_SPAWN_MOB_AT(3012, Type.VISUAL, Boolean.class),
    TRIAL_SPAWNER_DETECT_PLAYER(3013, Type.VISUAL, Integer.class),
    TRIAL_SPAWNER_EJECT_ITEM(3014, Type.VISUAL),
    VAULT_ACTIVATE(3015, Type.VISUAL, Boolean.class),
    VAULT_DEACTIVATE(3016, Type.VISUAL, Boolean.class),
    VAULT_EJECT_ITEM(3017, Type.VISUAL),
    SPAWN_COBWEB(3018, Type.VISUAL),
    TRIAL_SPAWNER_DETECT_PLAYER_OMINOUS(3019, Type.VISUAL, Integer.class),
    TRIAL_SPAWNER_BECOME_OMINOUS(3020, Type.VISUAL, Boolean.class),
    TRIAL_SPAWNER_SPAWN_ITEM(3021, Type.VISUAL, Boolean.class),
    SOUND_WITH_CHARGE_SHOT(1051, Type.SOUND);

    private final int id;
    private final Type type;
    private final Class<?> data;
    private final boolean active;
    private static final Map<Integer, Effect> BY_ID;

    static {
        var live = new HashMap<Integer, Effect>();
        for (Effect entry : values()) {
            if (entry.active && live.put(entry.id, entry) != null) {
                throw new IllegalStateException("Duplicate level event id " + entry.id);
            }
        }
        BY_ID = Map.copyOf(live);
    }

    Effect(int id, Type type) { this(id, type, null); }
    Effect(int id, Type type, Class<?> data) { this(id, type, data, true); }

    Effect(int id, Type type, Class<?> data, boolean active) {
        this.id = id;
        this.type = type;
        this.data = data;
        this.active = active;
    }

    public int getId() { return id; }
    public Type getType() { return type; }
    public Class<?> getData() { return data; }
    public static Effect getById(int id) { return BY_ID.get(id); }

    public boolean isApplicable(Object value) {
        return data != null && (data.isAssignableFrom(value.getClass())
                || this == STEP_SOUND && value instanceof Material);
    }

    public enum Type { SOUND, VISUAL }
}
