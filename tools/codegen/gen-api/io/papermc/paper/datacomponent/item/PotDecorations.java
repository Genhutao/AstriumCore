package io.papermc.paper.datacomponent.item;

public interface PotDecorations {
    static io.papermc.paper.datacomponent.item.PotDecorations potDecorations(org.bukkit.inventory.ItemType p0, org.bukkit.inventory.ItemType p1, org.bukkit.inventory.ItemType p2, org.bukkit.inventory.ItemType p3) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.PotDecorations.Builder potDecorations() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.inventory.ItemType back();
    org.bukkit.inventory.ItemType left();
    org.bukkit.inventory.ItemType right();
    org.bukkit.inventory.ItemType front();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.PotDecorations> {
        io.papermc.paper.datacomponent.item.PotDecorations.Builder back(org.bukkit.inventory.ItemType p0);
        io.papermc.paper.datacomponent.item.PotDecorations.Builder left(org.bukkit.inventory.ItemType p0);
        io.papermc.paper.datacomponent.item.PotDecorations.Builder right(org.bukkit.inventory.ItemType p0);
        io.papermc.paper.datacomponent.item.PotDecorations.Builder front(org.bukkit.inventory.ItemType p0);
    }
}
