package io.papermc.paper.datacomponent.item.blocksattacks;

public interface BlocksAttacksBridge {
    java.util.Optional<io.papermc.paper.datacomponent.item.blocksattacks.BlocksAttacksBridge> BRIDGE = null;
    static io.papermc.paper.datacomponent.item.blocksattacks.BlocksAttacksBridge bridge() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.Builder blocksAttacksDamageReduction();
    io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction.Builder blocksAttacksItemDamageFunction();
}
