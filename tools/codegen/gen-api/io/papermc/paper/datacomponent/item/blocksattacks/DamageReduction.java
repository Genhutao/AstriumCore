package io.papermc.paper.datacomponent.item.blocksattacks;

public interface DamageReduction {
    static io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.Builder damageReduction() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.damage.DamageType> type();
    float horizontalBlockingAngle();
    float base();
    float factor();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction> {
        io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.Builder type(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.damage.DamageType> p0);
        io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.Builder horizontalBlockingAngle(float p0);
        io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.Builder base(float p0);
        io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.Builder factor(float p0);
    }
}
