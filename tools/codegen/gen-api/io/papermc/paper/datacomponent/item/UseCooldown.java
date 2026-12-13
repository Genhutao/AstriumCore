package io.papermc.paper.datacomponent.item;

public interface UseCooldown {
    static io.papermc.paper.datacomponent.item.UseCooldown.Builder useCooldown(float p0) { throw new UnsupportedOperationException("stub"); }
    float seconds();
    net.kyori.adventure.key.Key cooldownGroup();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.UseCooldown> {
        io.papermc.paper.datacomponent.item.UseCooldown.Builder cooldownGroup(net.kyori.adventure.key.Key p0);
    }
}
