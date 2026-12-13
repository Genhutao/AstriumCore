package io.papermc.paper.datacomponent.item;

public interface ChargedProjectiles {
    static io.papermc.paper.datacomponent.item.ChargedProjectiles chargedProjectiles(java.util.List<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ChargedProjectiles.Builder chargedProjectiles() { throw new UnsupportedOperationException("stub"); }
    java.util.List<org.bukkit.inventory.ItemStack> projectiles();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ChargedProjectiles> {
        io.papermc.paper.datacomponent.item.ChargedProjectiles.Builder add(org.bukkit.inventory.ItemStack p0);
        io.papermc.paper.datacomponent.item.ChargedProjectiles.Builder addAll(java.util.List<org.bukkit.inventory.ItemStack> p0);
    }
}
