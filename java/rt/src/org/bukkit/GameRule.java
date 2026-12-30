package org.bukkit;

import com.mcchajian.rt.bukkit.McGameRule;
import io.papermc.paper.world.flag.FeatureDependant;
import java.util.LinkedHashMap;
import java.util.Map;
import net.kyori.adventure.translation.Translatable;

/**
 * The descriptors live here so loading GameRules, GameRule or Registry first
 * yields the same objects. All per-world mutable state belongs to the world.
 */
public abstract class GameRule<T> implements Translatable, FeatureDependant, Keyed {
    private static final Map<NamespacedKey, GameRule<?>> RULES = new LinkedHashMap<>();

    static {
        register("advance_time", true);
        register("advance_weather", true);
        register("allow_entering_nether_using_portals", true);
        register("block_drops", true);
        register("block_explosion_drop_decay", true);
        register("command_block_output", true);
        register("command_blocks_work", true);
        register("drowning_damage", true);
        register("elytra_movement_check", true);
        register("ender_pearls_vanish_on_death", true);
        register("entity_drops", true);
        register("fall_damage", true);
        register("fire_damage", true);
        register("fire_spread_radius_around_player", 128);
        register("forgive_dead_players", true);
        register("freeze_damage", true);
        register("global_sound_events", true);
        register("immediate_respawn", false);
        register("keep_inventory", false);
        register("lava_source_conversion", false);
        register("limited_crafting", false);
        register("locator_bar", true);
        register("log_admin_commands", true);
        register("max_block_modifications", 32768);
        register("max_command_forks", 65536);
        register("max_command_sequence_length", 65536);
        register("max_entity_cramming", 24);
        register("max_minecart_speed", 8);
        register("max_snow_accumulation_height", 1);
        register("mob_drops", true);
        register("mob_explosion_drop_decay", true);
        register("mob_griefing", true);
        register("natural_health_regeneration", true);
        register("player_movement_check", true);
        register("players_nether_portal_creative_delay", 0);
        register("players_nether_portal_default_delay", 80);
        register("players_sleeping_percentage", 100);
        register("projectiles_can_break_blocks", true);
        register("pvp", true);
        register("raids", true);
        register("random_tick_speed", 3);
        register("reduced_debug_info", false);
        register("respawn_radius", 10);
        register("send_command_feedback", true);
        register("show_advancement_messages", true);
        register("show_death_messages", true);
        register("spawn_mobs", true);
        register("spawn_monsters", true);
        register("spawn_patrols", true);
        register("spawn_phantoms", true);
        register("spawn_wandering_traders", true);
        register("spawn_wardens", true);
        register("spawner_blocks_work", true);
        register("spectators_generate_chunks", true);
        register("spread_vines", true);
        register("tnt_explodes", true);
        register("tnt_explosion_drop_decay", false);
        register("universal_anger", false);
        register("water_source_conversion", true);
    }

    private static boolean bool(String value) {
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IllegalArgumentException("Invalid Boolean game rule");
    }

    private static void register(String path, boolean value) {
        var rule = new McGameRule<>(path, Boolean.class, value, GameRule::bool, Object::toString);
        RULES.put(rule.getKey(), rule);
    }

    private static void register(String path, int value) {
        var rule = new McGameRule<>(path, Integer.class, value, Integer::valueOf, Object::toString);
        RULES.put(rule.getKey(), rule);
    }

    private static GameRule<Boolean> inverse(String path) {
        return new McGameRule<>(path, Boolean.class, false, s -> !bool(s), v -> Boolean.toString(!v));
    }

    static <T> GameRule<T> canonical(String path, Class<T> type) {
        GameRule<T> rule = getByName(path);
        if (rule == null || rule.getType() != type) throw new ExceptionInInitializerError(path);
        return rule;
    }

    public abstract String getName();
    public abstract Class<T> getType();
    @Override public abstract String translationKey();

    @SuppressWarnings("unchecked")
    public static <T> GameRule<T> getByName(String name) {
        if (name == null) throw new IllegalArgumentException("Rule cannot be null");
        try {
            return (GameRule<T>) RULES.get(NamespacedKey.fromString(name));
        } catch (IllegalArgumentException invalidKey) {
            return null;
        }
    }

    public static GameRule<?>[] values() {
        return RULES.values().toArray(GameRule<?>[]::new);
    }

    // Only view conversions create distinct objects. They never enter the registry.
    public static final GameRule<Boolean> ANNOUNCE_ADVANCEMENTS = canonical("show_advancement_messages", Boolean.class);
    public static final GameRule<Boolean> COMMAND_BLOCK_OUTPUT = canonical("command_block_output", Boolean.class);
    public static final GameRule<Boolean> DISABLE_PLAYER_MOVEMENT_CHECK = inverse("player_movement_check");
    public static final GameRule<Boolean> DISABLE_ELYTRA_MOVEMENT_CHECK = inverse("elytra_movement_check");
    public static final GameRule<Boolean> DO_DAYLIGHT_CYCLE = canonical("advance_time", Boolean.class);
    public static final GameRule<Boolean> DO_ENTITY_DROPS = canonical("entity_drops", Boolean.class);
    public static final GameRule<Boolean> DO_FIRE_TICK = new McGameRule<>(
            "fire_spread_radius_around_player", Boolean.class, true,
            radius -> Integer.parseInt(radius) != 0, on -> on ? "128" : "0");
    public static final GameRule<Boolean> DO_LIMITED_CRAFTING = canonical("limited_crafting", Boolean.class);
    public static final GameRule<Boolean> PROJECTILES_CAN_BREAK_BLOCKS = canonical("projectiles_can_break_blocks", Boolean.class);
    public static final GameRule<Boolean> DO_MOB_LOOT = canonical("mob_drops", Boolean.class);
    public static final GameRule<Boolean> DO_MOB_SPAWNING = canonical("spawn_mobs", Boolean.class);
    public static final GameRule<Boolean> DO_TILE_DROPS = canonical("block_drops", Boolean.class);
    public static final GameRule<Boolean> DO_WEATHER_CYCLE = canonical("advance_weather", Boolean.class);
    public static final GameRule<Boolean> KEEP_INVENTORY = canonical("keep_inventory", Boolean.class);
    public static final GameRule<Boolean> LOG_ADMIN_COMMANDS = canonical("log_admin_commands", Boolean.class);
    public static final GameRule<Boolean> MOB_GRIEFING = canonical("mob_griefing", Boolean.class);
    public static final GameRule<Boolean> NATURAL_REGENERATION = canonical("natural_health_regeneration", Boolean.class);
    public static final GameRule<Boolean> REDUCED_DEBUG_INFO = canonical("reduced_debug_info", Boolean.class);
    public static final GameRule<Boolean> SEND_COMMAND_FEEDBACK = canonical("send_command_feedback", Boolean.class);
    public static final GameRule<Boolean> SHOW_DEATH_MESSAGES = canonical("show_death_messages", Boolean.class);
    public static final GameRule<Boolean> SPECTATORS_GENERATE_CHUNKS = canonical("spectators_generate_chunks", Boolean.class);
    public static final GameRule<Boolean> DISABLE_RAIDS = inverse("raids");
    public static final GameRule<Boolean> DO_INSOMNIA = canonical("spawn_phantoms", Boolean.class);
    public static final GameRule<Boolean> DO_IMMEDIATE_RESPAWN = canonical("immediate_respawn", Boolean.class);
    public static final GameRule<Boolean> DROWNING_DAMAGE = canonical("drowning_damage", Boolean.class);
    public static final GameRule<Boolean> FALL_DAMAGE = canonical("fall_damage", Boolean.class);
    public static final GameRule<Boolean> FIRE_DAMAGE = canonical("fire_damage", Boolean.class);
    public static final GameRule<Boolean> FREEZE_DAMAGE = canonical("freeze_damage", Boolean.class);
    public static final GameRule<Boolean> DO_PATROL_SPAWNING = canonical("spawn_patrols", Boolean.class);
    public static final GameRule<Boolean> DO_TRADER_SPAWNING = canonical("spawn_wandering_traders", Boolean.class);
    public static final GameRule<Boolean> DO_WARDEN_SPAWNING = canonical("spawn_wardens", Boolean.class);
    public static final GameRule<Boolean> FORGIVE_DEAD_PLAYERS = canonical("forgive_dead_players", Boolean.class);
    public static final GameRule<Boolean> UNIVERSAL_ANGER = canonical("universal_anger", Boolean.class);
    public static final GameRule<Boolean> BLOCK_EXPLOSION_DROP_DECAY = canonical("block_explosion_drop_decay", Boolean.class);
    public static final GameRule<Boolean> MOB_EXPLOSION_DROP_DECAY = canonical("mob_explosion_drop_decay", Boolean.class);
    public static final GameRule<Boolean> TNT_EXPLOSION_DROP_DECAY = canonical("tnt_explosion_drop_decay", Boolean.class);
    public static final GameRule<Boolean> WATER_SOURCE_CONVERSION = canonical("water_source_conversion", Boolean.class);
    public static final GameRule<Boolean> LAVA_SOURCE_CONVERSION = canonical("lava_source_conversion", Boolean.class);
    public static final GameRule<Boolean> GLOBAL_SOUND_EVENTS = canonical("global_sound_events", Boolean.class);
    public static final GameRule<Boolean> DO_VINES_SPREAD = canonical("spread_vines", Boolean.class);
    public static final GameRule<Boolean> ENDER_PEARLS_VANISH_ON_DEATH = canonical("ender_pearls_vanish_on_death", Boolean.class);
    public static final GameRule<Boolean> ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER = new McGameRule<>(
            "fire_spread_radius_around_player", Boolean.class, false,
            radius -> Integer.parseInt(radius) == -1, on -> on ? "-1" : "128");
    public static final GameRule<Boolean> TNT_EXPLODES = canonical("tnt_explodes", Boolean.class);
    public static final GameRule<Boolean> LOCATOR_BAR = canonical("locator_bar", Boolean.class);
    public static final GameRule<Boolean> PVP = canonical("pvp", Boolean.class);
    public static final GameRule<Boolean> SPAWN_MONSTERS = canonical("spawn_monsters", Boolean.class);
    public static final GameRule<Boolean> ALLOW_ENTERING_NETHER_USING_PORTALS = canonical("allow_entering_nether_using_portals", Boolean.class);
    public static final GameRule<Boolean> COMMAND_BLOCKS_ENABLED = canonical("command_blocks_work", Boolean.class);
    public static final GameRule<Boolean> SPAWNER_BLOCKS_ENABLED = canonical("spawner_blocks_work", Boolean.class);
    public static final GameRule<Integer> RANDOM_TICK_SPEED = canonical("random_tick_speed", Integer.class);
    public static final GameRule<Integer> SPAWN_RADIUS = canonical("respawn_radius", Integer.class);
    public static final GameRule<Integer> MAX_ENTITY_CRAMMING = canonical("max_entity_cramming", Integer.class);
    public static final GameRule<Integer> MAX_COMMAND_CHAIN_LENGTH = canonical("max_command_sequence_length", Integer.class);
    public static final GameRule<Integer> MAX_COMMAND_FORK_COUNT = canonical("max_command_forks", Integer.class);
    public static final GameRule<Integer> COMMAND_MODIFICATION_BLOCK_LIMIT = canonical("max_block_modifications", Integer.class);
    public static final GameRule<Integer> PLAYERS_SLEEPING_PERCENTAGE = canonical("players_sleeping_percentage", Integer.class);
    public static final GameRule<Integer> SNOW_ACCUMULATION_HEIGHT = canonical("max_snow_accumulation_height", Integer.class);
    public static final GameRule<Integer> PLAYERS_NETHER_PORTAL_DEFAULT_DELAY = canonical("players_nether_portal_default_delay", Integer.class);
    public static final GameRule<Integer> PLAYERS_NETHER_PORTAL_CREATIVE_DELAY = canonical("players_nether_portal_creative_delay", Integer.class);
    public static final GameRule<Integer> MINECART_MAX_SPEED = canonical("max_minecart_speed", Integer.class);
}
