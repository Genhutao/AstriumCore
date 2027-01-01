package com.mcchajian.rt.inventory;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Shared view of registry ids, supported items and exclusive sets for 1.21.11. */
public final class EnchantmentRules {
    private EnchantmentRules() {}

    public static int minCost(int id, int level) {
        return EnchantingData.MIN_BASE[id] + EnchantingData.MIN_PER[id] * (level - 1);
    }

    public static int maxCost(int id, int level) {
        return EnchantingData.MAX_BASE[id] + EnchantingData.MAX_PER[id] * (level - 1);
    }

    public static List<String> tableOrder() {
        return Arrays.stream(EnchantingData.IN_TABLE_ORDER)
                .mapToObj(id -> "minecraft:" + EnchantingData.KEYS[id]).toList();
    }

    /** Unweighted single enchantment, or the normal weighted level path with a custom candidate set. */
    public static Map<String, Integer> roll(Random random, ItemStack stack, int[] options,
                                            boolean compatibleOnly, Integer levels) {
        if (stack == null || stack.isEmpty() || options.length == 0) return Map.of();
        if (levels != null) {
            if (levels < 0 || levels > 1_000_000_000) throw new IllegalArgumentException("Invalid enchantment level");
            var output = new LinkedHashMap<String, Integer>();
            for (var selected : EnchantingRules.select(random, stack, levels, options)) {
                output.put("minecraft:" + EnchantingData.KEYS[selected[0]], selected[1]);
            }
            return output;
        }
        int remaining = 0;
        int selected = -1;
        boolean restrict = compatibleOnly && stack.getType() != Material.BOOK;
        for (int candidate : options) {
            if (restrict && !supported(candidate, stack)) continue;
            if (random.nextInt(++remaining) == 0) selected = candidate;
        }
        if (selected < 0) return Map.of();
        return Map.of("minecraft:" + EnchantingData.KEYS[selected],
                1 + random.nextInt(EnchantingData.MAX_LEVEL[selected]));
    }

    public static boolean compatible(int a, int b) {
        return a != b && !commaContains(EnchantingData.CONFLICTS[a], EnchantingData.KEYS[b])
                && !commaContains(EnchantingData.CONFLICTS[b], EnchantingData.KEYS[a]);
    }

    public static boolean supported(int id, ItemStack stack) {
        return stack.getType() != null && !stack.isEmpty()
                && commaContains(EnchantingData.SUPPORTED[id], stack.getType().name().toLowerCase(Locale.ROOT));
    }

    // Books predating the stored component in this runtime used active enchantments.
    static Map<Enchantment, Integer> crafting(ItemMeta meta) {
        return meta instanceof BookEnchantments book && book.hasStoredEnchants()
                ? book.getStoredEnchants() : meta.getEnchants();
    }

    static void replace(ItemMeta meta, Map<Enchantment, Integer> levels) {
        meta.removeEnchantments();
        if (meta instanceof BookEnchantments book) {
            book.storedEnchantments = null;
            levels.forEach((key, level) -> book.addStoredEnchant(key, level, true));
        } else {
            levels.forEach((key, level) -> meta.addEnchant(key, level, true));
        }
    }

    static boolean commaContains(final String row, final String value) {
        if (row == null || row.isEmpty()) {
            return false;
        }
        int start = 0;
        while (start <= row.length()) {
            final int comma = row.indexOf(',', start);
            final int end = comma < 0 ? row.length() : comma;
            if (end - start == value.length() && row.regionMatches(start, value, 0, value.length())) {
                return true;
            }
            if (comma < 0) {
                break;
            }
            start = comma + 1;
        }
        return false;
    }
}
