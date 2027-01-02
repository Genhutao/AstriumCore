package com.mcchajian.rt.bukkit;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.GameRule;

/** Resolves both public APIs and the command line to the same typed storage key. */
public final class GameRuleBindings {
    private GameRuleBindings() {}

    private static final Map<String, GameRule<?>> BY_NAME = new LinkedHashMap<>();
    private static final Set<String> SIMULATION = Set.of(
            "fire_damage", "fall_damage", "drowning_damage", "freeze_damage",
            "allow_entering_nether_using_portals", "players_nether_portal_default_delay",
            "players_nether_portal_creative_delay", "water_source_conversion",
            "lava_source_conversion", "spawn_monsters", "players_sleeping_percentage",
            "ender_pearls_vanish_on_death", "entity_drops", "mob_griefing",
            "block_explosion_drop_decay", "mob_explosion_drop_decay",
            "forgive_dead_players", "universal_anger", "max_entity_cramming");
    private static final Set<String> WRITABLE = Set.of(
            "advance_time", "advance_weather", "spawn_mobs", "mob_drops", "block_drops",
            "fire_spread_radius_around_player", "random_tick_speed", "pvp", "keep_inventory",
            "immediate_respawn", "natural_health_regeneration", "max_block_modifications");

    static {
        for (GameRule<?> rule : GameRule.values()) {
            String path = rule.getKey().getKey();
            BY_NAME.put(path, rule);
            BY_NAME.put(path.replace("_", ""), rule);
        }
        alias("announceAdvancements", GameRule.ANNOUNCE_ADVANCEMENTS);
        alias("doDaylightCycle", GameRule.DO_DAYLIGHT_CYCLE);
        alias("doWeatherCycle", GameRule.DO_WEATHER_CYCLE);
        alias("doEntityDrops", GameRule.DO_ENTITY_DROPS);
        alias("doMobLoot", GameRule.DO_MOB_LOOT);
        alias("doTileDrops", GameRule.DO_TILE_DROPS);
        alias("doMobSpawning", GameRule.DO_MOB_SPAWNING);
        alias("doPatrolSpawning", GameRule.DO_PATROL_SPAWNING);
        alias("doTraderSpawning", GameRule.DO_TRADER_SPAWNING);
        alias("doWardenSpawning", GameRule.DO_WARDEN_SPAWNING);
        alias("doInsomnia", GameRule.DO_INSOMNIA);
        alias("naturalRegeneration", GameRule.NATURAL_REGENERATION);
        alias("doLimitedCrafting", GameRule.DO_LIMITED_CRAFTING);
        alias("doImmediateRespawn", GameRule.DO_IMMEDIATE_RESPAWN);
        alias("doVinesSpread", GameRule.DO_VINES_SPREAD);
        alias("disableRaids", GameRule.DISABLE_RAIDS);
        alias("disablePlayerMovementCheck", GameRule.DISABLE_PLAYER_MOVEMENT_CHECK);
        alias("disableElytraMovementCheck", GameRule.DISABLE_ELYTRA_MOVEMENT_CHECK);
        alias("doFireTick", GameRule.DO_FIRE_TICK);
        alias("allowFireTicksAwayFromPlayer", GameRule.ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER);
        alias("commandBlocksEnabled", GameRule.COMMAND_BLOCKS_ENABLED);
        alias("spawnerBlocksEnabled", GameRule.SPAWNER_BLOCKS_ENABLED);
        alias("spawnRadius", GameRule.SPAWN_RADIUS);
        alias("maxCommandChainLength", GameRule.MAX_COMMAND_CHAIN_LENGTH);
        alias("maxCommandForkCount", GameRule.MAX_COMMAND_FORK_COUNT);
        alias("commandModificationBlockLimit", GameRule.COMMAND_MODIFICATION_BLOCK_LIMIT);
        alias("snowAccumulationHeight", GameRule.SNOW_ACCUMULATION_HEIGHT);
        alias("minecartMaxSpeed", GameRule.MINECART_MAX_SPEED);
    }

    private static void alias(String name, GameRule<?> rule) {
        BY_NAME.put(name.toLowerCase(Locale.ROOT), rule);
    }

    public static GameRule<?> find(String name) {
        if (name == null) return null;
        String key = name.toLowerCase(Locale.ROOT);
        if (key.startsWith("minecraft:")) key = key.substring("minecraft:".length());
        return BY_NAME.get(key);
    }

    public static boolean writable(GameRule<?> rule) {
        if (rule == null) return false;
        String path = rule.getKey().getKey();
        return WRITABLE.contains(path) || SIMULATION.contains(path);
    }

    static boolean isSimulationRule(String path) {
        return SIMULATION.contains(path);
    }

    static boolean setLiveValue(String path, String text) {
        int value = switch (text) {
            case "true" -> 1;
            case "false" -> 0;
            default -> Integer.parseInt(text);
        };
        if (value < 0) return false;
        try {
            return com.mcchajian.rt.NativeBridge.worldSetLiveRule(path, value);
        } catch (UnsatisfiedLinkError unbound) {
            return false;
        }
    }

    /** Use the same damage type memberships as the 1.21.11 damage_type tags. */
    public static boolean allowsDamage(String id) {
        if (id == null) return true;
        String path = id.startsWith("minecraft:") ? id.substring(10) : id;
        String rule = switch (path) {
            case "drown" -> "drowning_damage";
            case "fall", "ender_pearl", "stalagmite" -> "fall_damage";
            case "in_fire", "campfire", "on_fire", "lava", "hot_floor", "unattributed_fireball",
                 "fireball" -> "fire_damage";
            case "freeze" -> "freeze_damage";
            default -> null;
        };
        return rule == null || liveValue(rule) != 0;
    }

    static int liveValue(String path) {
        try {
            return com.mcchajian.rt.NativeBridge.worldLiveRule(path);
        } catch (UnsatisfiedLinkError unbound) {
            return -1;
        }
    }

    public static String integerRange(GameRule<?> rule) {
        return switch (rule.getKey().getKey()) {
            case "random_tick_speed" -> "between 0 and 4096";
            case "fire_spread_radius_around_player" -> ">= -1";
            case "players_nether_portal_default_delay", "players_nether_portal_creative_delay",
                    "players_sleeping_percentage", "max_entity_cramming" -> ">= 0";
            default -> ">= 1";
        };
    }

    /** Enforce live limits before crossing JNI. The random tick cap is host-specific. */
    static boolean valid(String path, int value) {
        return switch (path) {
            case "random_tick_speed" -> value >= 0 && value <= 4096;
            case "fire_spread_radius_around_player" -> value >= -1;
            case "max_block_modifications" -> value >= 1;
            default -> false;
        };
    }

    static <T> String toStorage(GameRule<T> rule, String value) {
        if (value == null) return null;
        Class<T> type = rule.getType();
        if (type == Boolean.class) {
            if (!"true".equals(value) && !"false".equals(value)) return null;
            return McGameRule.require(rule).toStorage(type.cast(Boolean.valueOf(value)));
        }
        try {
            return Integer.toString(Integer.parseInt(value.trim()));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
