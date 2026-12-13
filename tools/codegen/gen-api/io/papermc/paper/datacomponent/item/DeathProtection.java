package io.papermc.paper.datacomponent.item;

public interface DeathProtection {
    static io.papermc.paper.datacomponent.item.DeathProtection deathProtection(java.util.List<io.papermc.paper.datacomponent.item.consumable.ConsumeEffect> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.DeathProtection.Builder deathProtection() { throw new UnsupportedOperationException("stub"); }
    java.util.List<io.papermc.paper.datacomponent.item.consumable.ConsumeEffect> deathEffects();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.DeathProtection> {
        io.papermc.paper.datacomponent.item.DeathProtection.Builder addEffect(io.papermc.paper.datacomponent.item.consumable.ConsumeEffect p0);
        io.papermc.paper.datacomponent.item.DeathProtection.Builder addEffects(java.util.List<io.papermc.paper.datacomponent.item.consumable.ConsumeEffect> p0);
    }
}
