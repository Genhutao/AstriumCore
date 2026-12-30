package com.mcchajian.rt.inventory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/** Only enchanted books expose the storage-specific Bukkit view. */
final class BookEnchantments extends ItemMetaImpl implements EnchantmentStorageMeta {
    @Override public boolean hasStoredEnchants() {
        return storedEnchantments != null && !storedEnchantments.isEmpty();
    }

    @Override public boolean hasStoredEnchant(Enchantment enchantment) {
        Objects.requireNonNull(enchantment, "enchantment");
        return hasStoredEnchants() && storedEnchantments.containsKey(enchantment);
    }

    @Override public int getStoredEnchantLevel(Enchantment enchantment) {
        return hasStoredEnchant(enchantment) ? storedEnchantments.get(enchantment) : 0;
    }

    @Override public Map<Enchantment, Integer> getStoredEnchants() {
        return hasStoredEnchants()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(storedEnchantments)) : Map.of();
    }

    @Override public boolean addStoredEnchant(Enchantment enchantment, int level, boolean ignore) {
        Objects.requireNonNull(enchantment, "enchantment");
        if (level < 1 || level > 255 || (!ignore && level > enchantment.getMaxLevel())) return false;
        if (storedEnchantments == null) storedEnchantments = new TreeMap<>(EnchantmentOrder.INSTANCE);
        return !Integer.valueOf(level).equals(storedEnchantments.put(enchantment, level));
    }

    @Override public boolean removeStoredEnchant(Enchantment enchantment) {
        if (!hasStoredEnchant(enchantment)) return false;
        storedEnchantments.remove(enchantment);
        if (storedEnchantments.isEmpty()) storedEnchantments = null;
        return true;
    }

    @Override public boolean hasConflictingStoredEnchant(Enchantment enchantment) {
        Objects.requireNonNull(enchantment, "enchantment");
        return hasStoredEnchants() && storedEnchantments.keySet().stream()
                .anyMatch(other -> other.conflictsWith(enchantment));
    }

    @Override public BookEnchantments clone() { return (BookEnchantments) copy(); }
}
