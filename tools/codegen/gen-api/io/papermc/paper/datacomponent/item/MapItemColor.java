package io.papermc.paper.datacomponent.item;

public interface MapItemColor {
    static io.papermc.paper.datacomponent.item.MapItemColor.Builder mapItemColor() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Color color();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.MapItemColor> {
        io.papermc.paper.datacomponent.item.MapItemColor.Builder color(org.bukkit.Color p0);
    }
}
