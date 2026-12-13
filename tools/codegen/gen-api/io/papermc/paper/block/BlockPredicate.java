package io.papermc.paper.block;

public interface BlockPredicate {
    static io.papermc.paper.block.BlockPredicate.Builder predicate() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.block.BlockType> blocks();
    public interface Builder {
        io.papermc.paper.block.BlockPredicate.Builder blocks(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.block.BlockType> p0);
        io.papermc.paper.block.BlockPredicate build();
    }
}
