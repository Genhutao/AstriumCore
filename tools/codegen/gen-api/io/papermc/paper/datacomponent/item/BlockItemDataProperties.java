package io.papermc.paper.datacomponent.item;

public interface BlockItemDataProperties {
    static io.papermc.paper.datacomponent.item.BlockItemDataProperties.Builder blockItemStateProperties() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.data.BlockData createBlockData(org.bukkit.block.BlockType p0);
    org.bukkit.block.data.BlockData applyTo(org.bukkit.block.data.BlockData p0);
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.BlockItemDataProperties> {
    }
}
