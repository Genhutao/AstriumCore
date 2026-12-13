package io.papermc.paper.datacomponent.item.blocksattacks;

public interface ItemDamageFunction {
    static io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction.Builder itemDamageFunction() { throw new UnsupportedOperationException("stub"); }
    float threshold();
    float base();
    float factor();
    int damageToApply(float p0);
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction> {
        io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction.Builder threshold(float p0);
        io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction.Builder base(float p0);
        io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction.Builder factor(float p0);
    }
}
