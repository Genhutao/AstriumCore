package org.bukkit.entity.memory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;

/** Typed memory identifiers. Support for a particular key depends on the entity. */
public final class MemoryKey<T> implements Keyed {
    private static final Map<NamespacedKey,MemoryKey<?>> KEYS = new LinkedHashMap<>();

    public static final MemoryKey<Boolean> ADMIRING_DISABLED = register("admiring_disabled", Boolean.class);
    public static final MemoryKey<Boolean> ADMIRING_ITEM = register("admiring_item", Boolean.class);
    public static final MemoryKey<UUID> ANGRY_AT = register("angry_at", UUID.class);
    public static final MemoryKey<Boolean> ATE_RECENTLY = register("ate_recently", Boolean.class);
    public static final MemoryKey<Boolean> ATTACK_COOLING_DOWN = register("attack_cooling_down", Boolean.class);
    public static final MemoryKey<Integer> ATTACK_TARGET_COOLDOWN = register("attack_target_cooldown", Integer.class);
    public static final MemoryKey<Long> CANT_REACH_WALK_TARGET_SINCE = register("cant_reach_walk_target_since", Long.class);
    public static final MemoryKey<Integer> CHARGE_COOLDOWN_TICKS = register("charge_cooldown_ticks", Integer.class);
    public static final MemoryKey<Boolean> DANCING = register("dancing", Boolean.class);
    public static final MemoryKey<Boolean> DANGER_DETECTED_RECENTLY = register("danger_detected_recently", Boolean.class);
    public static final MemoryKey<Boolean> DISABLE_WALK_TO_ADMIRE_ITEM = register("disable_walk_to_admire_item", Boolean.class);
    public static final MemoryKey<Integer> GAZE_COOLDOWN_TICKS = register("gaze_cooldown_ticks", Integer.class);
    public static final MemoryKey<Boolean> GOLEM_DETECTED_RECENTLY = register("golem_detected_recently", Boolean.class);
    public static final MemoryKey<Boolean> HAS_HUNTING_COOLDOWN = register("has_hunting_cooldown", Boolean.class);
    public static final MemoryKey<Long> HEARD_BELL_TIME = register("heard_bell_time", Long.class);
    public static final MemoryKey<Location> HIDING_PLACE = register("hiding_place", Location.class);
    public static final MemoryKey<Location> HOME = register("home", Location.class);
    public static final MemoryKey<Boolean> HUNTED_RECENTLY = register("hunted_recently", Boolean.class);
    public static final MemoryKey<Boolean> IS_PANICKING = register("is_panicking", Boolean.class);
    public static final MemoryKey<Boolean> IS_TEMPTED = register("is_tempted", Boolean.class);
    public static final MemoryKey<Integer> ITEM_PICKUP_COOLDOWN_TICKS = register("item_pickup_cooldown_ticks", Integer.class);
    public static final MemoryKey<Location> JOB_SITE = register("job_site", Location.class);
    public static final MemoryKey<Long> LAST_SLEPT = register("last_slept", Long.class);
    public static final MemoryKey<Long> LAST_WOKEN = register("last_woken", Long.class);
    public static final MemoryKey<Long> LAST_WORKED_AT_POI = register("last_worked_at_poi", Long.class);
    public static final MemoryKey<Integer> LIKED_NOTEBLOCK_COOLDOWN_TICKS = register("liked_noteblock_cooldown_ticks", Integer.class);
    public static final MemoryKey<Location> LIKED_NOTEBLOCK_POSITION = register("liked_noteblock", Location.class);
    public static final MemoryKey<UUID> LIKED_PLAYER = register("liked_player", UUID.class);
    public static final MemoryKey<Integer> LONG_JUMP_COOLING_DOWN = register("long_jump_cooling_down", Integer.class);
    public static final MemoryKey<Boolean> LONG_JUMP_MID_JUMP = register("long_jump_mid_jump", Boolean.class);
    public static final MemoryKey<Location> MEETING_POINT = register("meeting_point", Location.class);
    public static final MemoryKey<Boolean> PACIFIED = register("pacified", Boolean.class);
    public static final MemoryKey<Integer> PLAY_DEAD_TICKS = register("play_dead_ticks", Integer.class);
    public static final MemoryKey<Location> POTENTIAL_JOB_SITE = register("potential_job_site", Location.class);
    public static final MemoryKey<Integer> RAM_COOLDOWN_TICKS = register("ram_cooldown_ticks", Integer.class);
    public static final MemoryKey<Boolean> SNIFFER_DIGGING = register("sniffer_digging", Boolean.class);
    public static final MemoryKey<Location> SNIFFER_EXPLORED_POSITIONS = register("sniffer_explored_positions", Location.class);
    public static final MemoryKey<Boolean> SNIFFER_HAPPY = register("sniffer_happy", Boolean.class);
    public static final MemoryKey<Integer> SPEAR_ENGAGE_TIME = register("spear_engage_time", Integer.class);
    public static final MemoryKey<Integer> SPEAR_FLEEING_TIME = register("spear_fleeing_time", Integer.class);
    public static final MemoryKey<Integer> TEMPTATION_COOLDOWN_TICKS = register("temptation_cooldown_ticks", Integer.class);
    public static final MemoryKey<Integer> TIME_TRYING_TO_REACH_ADMIRE_ITEM = register("time_trying_to_reach_admire_item", Integer.class);
    public static final MemoryKey<Integer> TRANSPORT_ITEMS_COOLDOWN_TICKS = register("transport_items_cooldown_ticks", Integer.class);
    public static final MemoryKey<Boolean> UNIVERSAL_ANGER = register("universal_anger", Boolean.class);
    public static final MemoryKey<Integer> VISIBLE_ADULT_HOGLIN_COUNT = register("visible_adult_hoglin_count", Integer.class);
    public static final MemoryKey<Integer> VISIBLE_ADULT_PIGLIN_COUNT = register("visible_adult_piglin_count", Integer.class);

    private static final Set<MemoryKey<?>> VALUES = Collections.unmodifiableSet(new LinkedHashSet<>(KEYS.values()));
    private final NamespacedKey key;
    private final Class<T> type;

    private MemoryKey(NamespacedKey key, Class<T> type) {
        this.key = key;
        this.type = type;
    }

    private static <T> MemoryKey<T> register(String name, Class<T> type) {
        var value = new MemoryKey<>(NamespacedKey.minecraft(name),type);
        if (KEYS.putIfAbsent(value.key,value) != null) throw new IllegalStateException("Duplicate memory " + name);
        return value;
    }

    @Override public NamespacedKey getKey() { return key; }
    public Class<T> getMemoryClass() { return type; }
    public static MemoryKey<?> getByKey(NamespacedKey key) { return KEYS.get(key); }
    public static Set<MemoryKey<?>> values() { return VALUES; }
}
