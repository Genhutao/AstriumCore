package io.papermc.paper.entity;

public interface PlayerGiveResult {
    java.util.Collection<org.bukkit.inventory.ItemStack> leftovers();
    java.util.Collection<org.bukkit.entity.Item> drops();
}
