package io.papermc.paper.datacomponent.item;

public interface Tool {
    static io.papermc.paper.datacomponent.item.Tool.Builder tool() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.Tool.Rule rule(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.block.BlockType> p0, java.lang.Float p1, net.kyori.adventure.util.TriState p2) { throw new UnsupportedOperationException("stub"); }
    float defaultMiningSpeed();
    int damagePerBlock();
    java.util.List<io.papermc.paper.datacomponent.item.Tool.Rule> rules();
    boolean canDestroyBlocksInCreative();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.Tool> {
        io.papermc.paper.datacomponent.item.Tool.Builder damagePerBlock(int p0);
        io.papermc.paper.datacomponent.item.Tool.Builder defaultMiningSpeed(float p0);
        io.papermc.paper.datacomponent.item.Tool.Builder addRule(io.papermc.paper.datacomponent.item.Tool.Rule p0);
        io.papermc.paper.datacomponent.item.Tool.Builder canDestroyBlocksInCreative(boolean p0);
        io.papermc.paper.datacomponent.item.Tool.Builder addRules(java.util.Collection<io.papermc.paper.datacomponent.item.Tool.Rule> p0);
    }
    public interface Rule {
        io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.block.BlockType> blocks();
        java.lang.Float speed();
        net.kyori.adventure.util.TriState correctForDrops();
    }
}
