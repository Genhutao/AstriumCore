package io.papermc.paper.datacomponent.item;

public interface DyedItemColor {
    static io.papermc.paper.datacomponent.item.DyedItemColor dyedItemColor(org.bukkit.Color p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.DyedItemColor.Builder dyedItemColor() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Color color();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.DyedItemColor> {
        io.papermc.paper.datacomponent.item.DyedItemColor.Builder color(org.bukkit.Color p0);
    }
}
