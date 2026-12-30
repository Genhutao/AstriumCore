package org.bukkit.inventory.meta;

import java.util.Map;
import org.bukkit.enchantments.Enchantment;

/** Enchantments stored on a book, separate from the item's active effects. */
public interface EnchantmentStorageMeta extends ItemMeta {
    boolean hasStoredEnchants();
    boolean hasStoredEnchant(Enchantment enchantment);
    int getStoredEnchantLevel(Enchantment enchantment);
    Map<Enchantment, Integer> getStoredEnchants();
    boolean addStoredEnchant(Enchantment enchantment, int level, boolean ignoreLevelRestriction);
    boolean removeStoredEnchant(Enchantment enchantment);
    boolean hasConflictingStoredEnchant(Enchantment enchantment);
    @Override EnchantmentStorageMeta clone();
}
