package io.papermc.paper.datacomponent.item;

public interface ItemLore {
    static io.papermc.paper.datacomponent.item.ItemLore lore(java.util.List<? extends net.kyori.adventure.text.ComponentLike> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ItemLore.Builder lore() { throw new UnsupportedOperationException("stub"); }
    java.util.List<net.kyori.adventure.text.Component> lines();
    java.util.List<net.kyori.adventure.text.Component> styledLines();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ItemLore> {
        io.papermc.paper.datacomponent.item.ItemLore.Builder lines(java.util.List<? extends net.kyori.adventure.text.ComponentLike> p0);
        io.papermc.paper.datacomponent.item.ItemLore.Builder addLine(net.kyori.adventure.text.ComponentLike p0);
        io.papermc.paper.datacomponent.item.ItemLore.Builder addLines(java.util.List<? extends net.kyori.adventure.text.ComponentLike> p0);
    }
}
