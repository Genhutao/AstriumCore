package io.papermc.paper.datacomponent.item;

public interface SeededContainerLoot {
    static io.papermc.paper.datacomponent.item.SeededContainerLoot seededContainerLoot(net.kyori.adventure.key.Key p0, long p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.SeededContainerLoot.Builder seededContainerLoot(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.key.Key lootTable();
    long seed();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.SeededContainerLoot> {
        io.papermc.paper.datacomponent.item.SeededContainerLoot.Builder lootTable(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.SeededContainerLoot.Builder seed(long p0);
    }
}
