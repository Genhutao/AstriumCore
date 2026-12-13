package io.papermc.paper.datacomponent.item;

public interface ItemEnchantments {
    static io.papermc.paper.datacomponent.item.ItemEnchantments itemEnchantments(java.util.Map<org.bukkit.enchantments.Enchantment, java.lang.Integer> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ItemEnchantments.Builder itemEnchantments() { throw new UnsupportedOperationException("stub"); }
    java.util.Map<org.bukkit.enchantments.Enchantment, java.lang.Integer> enchantments();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ItemEnchantments> {
        io.papermc.paper.datacomponent.item.ItemEnchantments.Builder add(org.bukkit.enchantments.Enchantment p0, int p1);
        io.papermc.paper.datacomponent.item.ItemEnchantments.Builder addAll(java.util.Map<org.bukkit.enchantments.Enchantment, java.lang.Integer> p0);
    }
}
