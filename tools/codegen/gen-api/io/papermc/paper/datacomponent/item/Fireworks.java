package io.papermc.paper.datacomponent.item;

public interface Fireworks {
    static io.papermc.paper.datacomponent.item.Fireworks fireworks(java.util.List<org.bukkit.FireworkEffect> p0, int p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.Fireworks.Builder fireworks() { throw new UnsupportedOperationException("stub"); }
    java.util.List<org.bukkit.FireworkEffect> effects();
    int flightDuration();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.Fireworks> {
        io.papermc.paper.datacomponent.item.Fireworks.Builder flightDuration(int p0);
        io.papermc.paper.datacomponent.item.Fireworks.Builder addEffect(org.bukkit.FireworkEffect p0);
        io.papermc.paper.datacomponent.item.Fireworks.Builder addEffects(java.util.List<org.bukkit.FireworkEffect> p0);
    }
}
