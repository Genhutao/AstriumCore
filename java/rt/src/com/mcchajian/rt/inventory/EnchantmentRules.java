package com.mcchajian.rt.inventory;

import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Shared view of registry ids, supported items and exclusive sets for 1.21.11. */
public final class EnchantmentRules {
    private EnchantmentRules() {}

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
