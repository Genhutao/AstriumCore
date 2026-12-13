package org.bukkit;

public abstract class GameRule<T extends java.lang.Object> implements net.kyori.adventure.translation.Translatable, io.papermc.paper.world.flag.FeatureDependant, org.bukkit.Keyed {
    public static final org.bukkit.GameRule<java.lang.Boolean> ANNOUNCE_ADVANCEMENTS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> COMMAND_BLOCK_OUTPUT = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DISABLE_PLAYER_MOVEMENT_CHECK = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DISABLE_ELYTRA_MOVEMENT_CHECK = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_DAYLIGHT_CYCLE = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_ENTITY_DROPS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_FIRE_TICK = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_LIMITED_CRAFTING = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> PROJECTILES_CAN_BREAK_BLOCKS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_MOB_LOOT = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_MOB_SPAWNING = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_TILE_DROPS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_WEATHER_CYCLE = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> KEEP_INVENTORY = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> LOG_ADMIN_COMMANDS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> MOB_GRIEFING = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> NATURAL_REGENERATION = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> REDUCED_DEBUG_INFO = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> SEND_COMMAND_FEEDBACK = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> SHOW_DEATH_MESSAGES = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> SPECTATORS_GENERATE_CHUNKS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DISABLE_RAIDS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_INSOMNIA = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_IMMEDIATE_RESPAWN = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DROWNING_DAMAGE = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> FALL_DAMAGE = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> FIRE_DAMAGE = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> FREEZE_DAMAGE = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_PATROL_SPAWNING = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_TRADER_SPAWNING = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_WARDEN_SPAWNING = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> FORGIVE_DEAD_PLAYERS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> UNIVERSAL_ANGER = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> BLOCK_EXPLOSION_DROP_DECAY = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> MOB_EXPLOSION_DROP_DECAY = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> TNT_EXPLOSION_DROP_DECAY = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> WATER_SOURCE_CONVERSION = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> LAVA_SOURCE_CONVERSION = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> GLOBAL_SOUND_EVENTS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> DO_VINES_SPREAD = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> ENDER_PEARLS_VANISH_ON_DEATH = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> ALLOW_FIRE_TICKS_AWAY_FROM_PLAYER = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> TNT_EXPLODES = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> LOCATOR_BAR = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> PVP = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> SPAWN_MONSTERS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> ALLOW_ENTERING_NETHER_USING_PORTALS = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> COMMAND_BLOCKS_ENABLED = null;
    public static final org.bukkit.GameRule<java.lang.Boolean> SPAWNER_BLOCKS_ENABLED = null;
    public static final org.bukkit.GameRule<java.lang.Integer> RANDOM_TICK_SPEED = null;
    public static final org.bukkit.GameRule<java.lang.Integer> SPAWN_RADIUS = null;
    public static final org.bukkit.GameRule<java.lang.Integer> MAX_ENTITY_CRAMMING = null;
    public static final org.bukkit.GameRule<java.lang.Integer> MAX_COMMAND_CHAIN_LENGTH = null;
    public static final org.bukkit.GameRule<java.lang.Integer> MAX_COMMAND_FORK_COUNT = null;
    public static final org.bukkit.GameRule<java.lang.Integer> COMMAND_MODIFICATION_BLOCK_LIMIT = null;
    public static final org.bukkit.GameRule<java.lang.Integer> PLAYERS_SLEEPING_PERCENTAGE = null;
    public static final org.bukkit.GameRule<java.lang.Integer> SNOW_ACCUMULATION_HEIGHT = null;
    public static final org.bukkit.GameRule<java.lang.Integer> PLAYERS_NETHER_PORTAL_DEFAULT_DELAY = null;
    public static final org.bukkit.GameRule<java.lang.Integer> PLAYERS_NETHER_PORTAL_CREATIVE_DELAY = null;
    public static final org.bukkit.GameRule<java.lang.Integer> MINECART_MAX_SPEED = null;
    public GameRule() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    private static java.util.function.UnaryOperator<java.lang.Boolean> inverseBool() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getName() { throw new UnsupportedOperationException("stub"); }
    public java.lang.Class<T> getType() { throw new UnsupportedOperationException("stub"); }
    public static <T extends java.lang.Object> org.bukkit.GameRule<T> getByName(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.GameRule<?>[] values() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String translationKey() { throw new UnsupportedOperationException("stub"); }
}
