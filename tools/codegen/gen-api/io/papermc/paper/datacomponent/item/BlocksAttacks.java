package io.papermc.paper.datacomponent.item;

public interface BlocksAttacks {
    static io.papermc.paper.datacomponent.item.BlocksAttacks.Builder blocksAttacks() { throw new UnsupportedOperationException("stub"); }
    float blockDelaySeconds();
    float disableCooldownScale();
    java.util.List<io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction> damageReductions();
    io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction itemDamage();
    io.papermc.paper.registry.tag.TagKey<org.bukkit.damage.DamageType> bypassedBy();
    net.kyori.adventure.key.Key blockSound();
    net.kyori.adventure.key.Key disableSound();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.BlocksAttacks> {
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder blockDelaySeconds(float p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder disableCooldownScale(float p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder addDamageReduction(io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder damageReductions(java.util.List<io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction> p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder itemDamage(io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder bypassedBy(io.papermc.paper.registry.tag.TagKey<org.bukkit.damage.DamageType> p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder blockSound(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.BlocksAttacks.Builder disableSound(net.kyori.adventure.key.Key p0);
    }
}
