package io.papermc.paper.datacomponent.item;

public interface Consumable extends io.papermc.paper.datacomponent.BuildableDataComponent<io.papermc.paper.datacomponent.item.Consumable, io.papermc.paper.datacomponent.item.Consumable.Builder> {
    static io.papermc.paper.datacomponent.item.Consumable.Builder consumable() { throw new UnsupportedOperationException("stub"); }
    float consumeSeconds();
    io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation animation();
    net.kyori.adventure.key.Key sound();
    boolean hasConsumeParticles();
    java.util.List<io.papermc.paper.datacomponent.item.consumable.ConsumeEffect> consumeEffects();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.Consumable> {
        io.papermc.paper.datacomponent.item.Consumable.Builder consumeSeconds(float p0);
        io.papermc.paper.datacomponent.item.Consumable.Builder animation(io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation p0);
        io.papermc.paper.datacomponent.item.Consumable.Builder sound(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.Consumable.Builder hasConsumeParticles(boolean p0);
        io.papermc.paper.datacomponent.item.Consumable.Builder effects(java.util.List<io.papermc.paper.datacomponent.item.consumable.ConsumeEffect> p0);
        io.papermc.paper.datacomponent.item.Consumable.Builder addEffect(io.papermc.paper.datacomponent.item.consumable.ConsumeEffect p0);
        io.papermc.paper.datacomponent.item.Consumable.Builder addEffects(java.util.List<io.papermc.paper.datacomponent.item.consumable.ConsumeEffect> p0);
    }
}
