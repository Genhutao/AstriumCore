package io.papermc.paper.datacomponent.item;

public interface AttackRange {
    static io.papermc.paper.datacomponent.item.AttackRange.Builder attackRange() { throw new UnsupportedOperationException("stub"); }
    float minReach();
    float maxReach();
    float minCreativeReach();
    float maxCreativeReach();
    float hitboxMargin();
    float mobFactor();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.AttackRange> {
        io.papermc.paper.datacomponent.item.AttackRange.Builder minReach(float p0);
        io.papermc.paper.datacomponent.item.AttackRange.Builder maxReach(float p0);
        io.papermc.paper.datacomponent.item.AttackRange.Builder minCreativeReach(float p0);
        io.papermc.paper.datacomponent.item.AttackRange.Builder maxCreativeReach(float p0);
        io.papermc.paper.datacomponent.item.AttackRange.Builder hitboxMargin(float p0);
        io.papermc.paper.datacomponent.item.AttackRange.Builder mobFactor(float p0);
    }
}
