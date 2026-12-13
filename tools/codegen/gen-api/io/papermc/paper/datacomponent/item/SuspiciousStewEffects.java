package io.papermc.paper.datacomponent.item;

public interface SuspiciousStewEffects {
    static io.papermc.paper.datacomponent.item.SuspiciousStewEffects suspiciousStewEffects(java.util.Collection<io.papermc.paper.potion.SuspiciousEffectEntry> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.SuspiciousStewEffects.Builder suspiciousStewEffects() { throw new UnsupportedOperationException("stub"); }
    java.util.List<io.papermc.paper.potion.SuspiciousEffectEntry> effects();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.SuspiciousStewEffects> {
        io.papermc.paper.datacomponent.item.SuspiciousStewEffects.Builder add(io.papermc.paper.potion.SuspiciousEffectEntry p0);
        io.papermc.paper.datacomponent.item.SuspiciousStewEffects.Builder addAll(java.util.Collection<io.papermc.paper.potion.SuspiciousEffectEntry> p0);
    }
}
