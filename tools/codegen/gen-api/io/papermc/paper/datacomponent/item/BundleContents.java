package io.papermc.paper.datacomponent.item;

public interface BundleContents {
    static io.papermc.paper.datacomponent.item.BundleContents bundleContents(java.util.List<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.BundleContents.Builder bundleContents() { throw new UnsupportedOperationException("stub"); }
    java.util.List<org.bukkit.inventory.ItemStack> contents();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.BundleContents> {
        io.papermc.paper.datacomponent.item.BundleContents.Builder add(org.bukkit.inventory.ItemStack p0);
        io.papermc.paper.datacomponent.item.BundleContents.Builder addAll(java.util.List<org.bukkit.inventory.ItemStack> p0);
    }
}
