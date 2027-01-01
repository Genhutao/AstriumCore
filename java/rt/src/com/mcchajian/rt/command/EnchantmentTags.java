package com.mcchajian.rt.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcchajian.rt.inventory.EnchantmentRules;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

/** Bounded option expansion for loot functions, item modifiers and the Bukkit enchantment registry. */
public final class EnchantmentTags {
    private static final Map<String, Integer> IDS = new LinkedHashMap<>();
    private static final List<String> TABLE = EnchantmentRules.tableOrder();
    private static final List<String> TREASURE;
    private static final int[] ALL;

    static {
        for (var enchantment : Enchantment.values()) {
            IDS.put(enchantment.getKey().toString(), enchantment.networkId());
        }
        TREASURE = IDS.keySet().stream().filter(id -> !TABLE.contains(id)).toList();
        ALL = IDS.values().stream().mapToInt(Integer::intValue).toArray();
    }

    private static final class Tags extends DataPackTags {
        Tags() { super("enchantment"); }

        @Override boolean memberExists(String id) { return IDS.containsKey(id); }

        @Override List<String> builtIn(String name) {
            return switch (name) {
                case "minecraft:non_treasure" -> TABLE;
                case "minecraft:treasure" -> TREASURE;
                case "minecraft:curse" -> List.of("minecraft:binding_curse", "minecraft:vanishing_curse");
                case "minecraft:smelts_loot" -> List.of("minecraft:fire_aspect");
                case "minecraft:double_trade_price" -> List.of("#minecraft:treasure");
                case "minecraft:in_enchanting_table", "minecraft:on_mob_spawn_equipment",
                        "minecraft:on_traded_equipment" -> List.of("#minecraft:non_treasure");
                case "minecraft:on_random_loot", "minecraft:tradeable" ->
                        List.of("#minecraft:non_treasure", "minecraft:binding_curse", "minecraft:vanishing_curse",
                                "minecraft:frost_walker", "minecraft:mending");
                default -> null;
            };
        }
    }

    /** A compiled set retains registry IDs, never outcomes or stacks from a previous command. */
    public static final class Options {
        private final int[] ids;
        private final boolean compatible;

        private Options(int[] ids, boolean compatible) {
            this.ids = ids;
            this.compatible = compatible;
        }

        public Map<String, Integer> roll(ItemStack item, Integer levels, Random random) {
            return EnchantmentRules.roll(random, item, ids, compatible, levels);
        }
    }

    private Tags graph;
    private Tags graph() {
        if (graph == null) graph = new Tags();
        return graph;
    }

    private static int requireId(String key) {
        Integer id = IDS.get(key);
        if (id == null) throw new IllegalArgumentException("Unknown enchantment: " + key);
        return id;
    }

    private static String option(JsonElement element) {
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Invalid enchantment option");
        }
        String id = CommandFunctions.functionKey(element.getAsString());
        if (id == null) throw new IllegalArgumentException("Invalid enchantment option");
        return id;
    }

    public Options compile(JsonObject fn) {
        JsonElement flag = fn.get("only_compatible");
        if (flag != null && (!flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean())) {
            throw new IllegalArgumentException("Invalid only_compatible flag");
        }
        boolean compatible = flag == null || flag.getAsBoolean();
        JsonElement value = fn.get("options");
        if (value == null) return new Options(ALL, compatible);
        if (value.isJsonArray()) {
            if (value.getAsJsonArray().size() > 256) throw new IllegalArgumentException("Too many enchantment options");
            var members = new LinkedHashSet<Integer>();
            for (JsonElement entry : value.getAsJsonArray()) members.add(requireId(option(entry)));
            return new Options(members.stream().mapToInt(Integer::intValue).toArray(), compatible);
        }
        String id = option(value);
        int[] ids = id.startsWith("#") ? graph().resolve(id, true).stream().mapToInt(EnchantmentTags::requireId).toArray()
                : new int[] {requireId(id)};
        return new Options(ids, compatible);
    }

    private record Flags(long generation, long curses, long treasure, long tradeable, long discoverable) {}
    private static volatile Flags cached;

    private static long membership(Tags tags, String name) {
        long bits = 0;
        for (String id : tags.resolve(name, true)) bits |= 1L << requireId(id);
        return bits;
    }

    /** A hot Bukkit getter must not open a jar or traverse data packs for every plugin call. */
    private static Flags current() {
        long generation = CommandFunctions.resourceGeneration();
        Flags ready = cached;
        if (ready != null && ready.generation == generation) return ready;
        Tags tags = new Tags();
        long trades = membership(tags, "tradeable");
        long discoverable = trades | membership(tags, "in_enchanting_table") | membership(tags, "on_random_loot")
                | membership(tags, "on_mob_spawn_equipment") | membership(tags, "on_traded_equipment");
        return cached = new Flags(generation, membership(tags, "curse"), membership(tags, "treasure"),
                trades, discoverable);
    }

    public static boolean cursed(int id) { return (current().curses & (1L << id)) != 0; }
    public static boolean treasure(int id) { return (current().treasure & (1L << id)) != 0; }
    public static boolean tradeable(int id) { return (current().tradeable & (1L << id)) != 0; }
    public static boolean discoverable(int id) { return (current().discoverable & (1L << id)) != 0; }
}
