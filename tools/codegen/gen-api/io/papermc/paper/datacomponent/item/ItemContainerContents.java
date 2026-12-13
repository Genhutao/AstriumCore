package io.papermc.paper.datacomponent.item;

public interface ItemContainerContents {
    static io.papermc.paper.datacomponent.item.ItemContainerContents containerContents(java.util.List<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ItemContainerContents.Builder containerContents() { throw new UnsupportedOperationException("stub"); }
    java.util.List<org.bukkit.inventory.ItemStack> contents();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ItemContainerContents> {
        io.papermc.paper.datacomponent.item.ItemContainerContents.Builder add(org.bukkit.inventory.ItemStack p0);
        io.papermc.paper.datacomponent.item.ItemContainerContents.Builder addAll(java.util.List<org.bukkit.inventory.ItemStack> p0);
    }
}
