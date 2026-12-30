package org.bukkit;

/** Canonical Paper game rules. Legacy names are exposed by GameRule. */
public final class GameRules {
    private GameRules() {}

    public static final GameRule<Boolean> ADVANCE_TIME = GameRule.canonical("advance_time", Boolean.class);
    public static final GameRule<Boolean> ADVANCE_WEATHER = GameRule.canonical("advance_weather", Boolean.class);
    public static final GameRule<Boolean> ALLOW_ENTERING_NETHER_USING_PORTALS = GameRule.canonical("allow_entering_nether_using_portals", Boolean.class);
    public static final GameRule<Boolean> BLOCK_DROPS = GameRule.canonical("block_drops", Boolean.class);
    public static final GameRule<Boolean> BLOCK_EXPLOSION_DROP_DECAY = GameRule.canonical("block_explosion_drop_decay", Boolean.class);
    public static final GameRule<Boolean> COMMAND_BLOCK_OUTPUT = GameRule.canonical("command_block_output", Boolean.class);
    public static final GameRule<Boolean> COMMAND_BLOCKS_WORK = GameRule.canonical("command_blocks_work", Boolean.class);
    public static final GameRule<Boolean> DROWNING_DAMAGE = GameRule.canonical("drowning_damage", Boolean.class);
    public static final GameRule<Boolean> ELYTRA_MOVEMENT_CHECK = GameRule.canonical("elytra_movement_check", Boolean.class);
    public static final GameRule<Boolean> ENDER_PEARLS_VANISH_ON_DEATH = GameRule.canonical("ender_pearls_vanish_on_death", Boolean.class);
    public static final GameRule<Boolean> ENTITY_DROPS = GameRule.canonical("entity_drops", Boolean.class);
    public static final GameRule<Boolean> FALL_DAMAGE = GameRule.canonical("fall_damage", Boolean.class);
    public static final GameRule<Boolean> FIRE_DAMAGE = GameRule.canonical("fire_damage", Boolean.class);
    public static final GameRule<Integer> FIRE_SPREAD_RADIUS_AROUND_PLAYER = GameRule.canonical("fire_spread_radius_around_player", Integer.class);
    public static final GameRule<Boolean> FORGIVE_DEAD_PLAYERS = GameRule.canonical("forgive_dead_players", Boolean.class);
    public static final GameRule<Boolean> FREEZE_DAMAGE = GameRule.canonical("freeze_damage", Boolean.class);
    public static final GameRule<Boolean> GLOBAL_SOUND_EVENTS = GameRule.canonical("global_sound_events", Boolean.class);
    public static final GameRule<Boolean> IMMEDIATE_RESPAWN = GameRule.canonical("immediate_respawn", Boolean.class);
    public static final GameRule<Boolean> KEEP_INVENTORY = GameRule.canonical("keep_inventory", Boolean.class);
    public static final GameRule<Boolean> LAVA_SOURCE_CONVERSION = GameRule.canonical("lava_source_conversion", Boolean.class);
    public static final GameRule<Boolean> LIMITED_CRAFTING = GameRule.canonical("limited_crafting", Boolean.class);
    public static final GameRule<Boolean> LOCATOR_BAR = GameRule.canonical("locator_bar", Boolean.class);
    public static final GameRule<Boolean> LOG_ADMIN_COMMANDS = GameRule.canonical("log_admin_commands", Boolean.class);
    public static final GameRule<Integer> MAX_BLOCK_MODIFICATIONS = GameRule.canonical("max_block_modifications", Integer.class);
    public static final GameRule<Integer> MAX_COMMAND_FORKS = GameRule.canonical("max_command_forks", Integer.class);
    public static final GameRule<Integer> MAX_COMMAND_SEQUENCE_LENGTH = GameRule.canonical("max_command_sequence_length", Integer.class);
    public static final GameRule<Integer> MAX_ENTITY_CRAMMING = GameRule.canonical("max_entity_cramming", Integer.class);
    public static final GameRule<Integer> MAX_MINECART_SPEED = GameRule.canonical("max_minecart_speed", Integer.class);
    public static final GameRule<Integer> MAX_SNOW_ACCUMULATION_HEIGHT = GameRule.canonical("max_snow_accumulation_height", Integer.class);
    public static final GameRule<Boolean> MOB_DROPS = GameRule.canonical("mob_drops", Boolean.class);
    public static final GameRule<Boolean> MOB_EXPLOSION_DROP_DECAY = GameRule.canonical("mob_explosion_drop_decay", Boolean.class);
    public static final GameRule<Boolean> MOB_GRIEFING = GameRule.canonical("mob_griefing", Boolean.class);
    public static final GameRule<Boolean> NATURAL_HEALTH_REGENERATION = GameRule.canonical("natural_health_regeneration", Boolean.class);
    public static final GameRule<Boolean> PLAYER_MOVEMENT_CHECK = GameRule.canonical("player_movement_check", Boolean.class);
    public static final GameRule<Integer> PLAYERS_NETHER_PORTAL_CREATIVE_DELAY = GameRule.canonical("players_nether_portal_creative_delay", Integer.class);
    public static final GameRule<Integer> PLAYERS_NETHER_PORTAL_DEFAULT_DELAY = GameRule.canonical("players_nether_portal_default_delay", Integer.class);
    public static final GameRule<Integer> PLAYERS_SLEEPING_PERCENTAGE = GameRule.canonical("players_sleeping_percentage", Integer.class);
    public static final GameRule<Boolean> PROJECTILES_CAN_BREAK_BLOCKS = GameRule.canonical("projectiles_can_break_blocks", Boolean.class);
    public static final GameRule<Boolean> PVP = GameRule.canonical("pvp", Boolean.class);
    public static final GameRule<Boolean> RAIDS = GameRule.canonical("raids", Boolean.class);
    public static final GameRule<Integer> RANDOM_TICK_SPEED = GameRule.canonical("random_tick_speed", Integer.class);
    public static final GameRule<Boolean> REDUCED_DEBUG_INFO = GameRule.canonical("reduced_debug_info", Boolean.class);
    public static final GameRule<Integer> RESPAWN_RADIUS = GameRule.canonical("respawn_radius", Integer.class);
    public static final GameRule<Boolean> SEND_COMMAND_FEEDBACK = GameRule.canonical("send_command_feedback", Boolean.class);
    public static final GameRule<Boolean> SHOW_ADVANCEMENT_MESSAGES = GameRule.canonical("show_advancement_messages", Boolean.class);
    public static final GameRule<Boolean> SHOW_DEATH_MESSAGES = GameRule.canonical("show_death_messages", Boolean.class);
    public static final GameRule<Boolean> SPAWN_MOBS = GameRule.canonical("spawn_mobs", Boolean.class);
    public static final GameRule<Boolean> SPAWN_MONSTERS = GameRule.canonical("spawn_monsters", Boolean.class);
    public static final GameRule<Boolean> SPAWN_PATROLS = GameRule.canonical("spawn_patrols", Boolean.class);
    public static final GameRule<Boolean> SPAWN_PHANTOMS = GameRule.canonical("spawn_phantoms", Boolean.class);
    public static final GameRule<Boolean> SPAWN_WANDERING_TRADERS = GameRule.canonical("spawn_wandering_traders", Boolean.class);
    public static final GameRule<Boolean> SPAWN_WARDENS = GameRule.canonical("spawn_wardens", Boolean.class);
    public static final GameRule<Boolean> SPAWNER_BLOCKS_WORK = GameRule.canonical("spawner_blocks_work", Boolean.class);
    public static final GameRule<Boolean> SPECTATORS_GENERATE_CHUNKS = GameRule.canonical("spectators_generate_chunks", Boolean.class);
    public static final GameRule<Boolean> SPREAD_VINES = GameRule.canonical("spread_vines", Boolean.class);
    public static final GameRule<Boolean> TNT_EXPLODES = GameRule.canonical("tnt_explodes", Boolean.class);
    public static final GameRule<Boolean> TNT_EXPLOSION_DROP_DECAY = GameRule.canonical("tnt_explosion_drop_decay", Boolean.class);
    public static final GameRule<Boolean> UNIVERSAL_ANGER = GameRule.canonical("universal_anger", Boolean.class);
    public static final GameRule<Boolean> WATER_SOURCE_CONVERSION = GameRule.canonical("water_source_conversion", Boolean.class);
}
