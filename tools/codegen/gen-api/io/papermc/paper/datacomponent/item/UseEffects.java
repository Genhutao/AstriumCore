package io.papermc.paper.datacomponent.item;

public interface UseEffects {
    static io.papermc.paper.datacomponent.item.UseEffects.Builder useEffects() { throw new UnsupportedOperationException("stub"); }
    boolean canSprint();
    boolean interactVibrations();
    float speedMultiplier();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.UseEffects> {
        io.papermc.paper.datacomponent.item.UseEffects.Builder canSprint(boolean p0);
        io.papermc.paper.datacomponent.item.UseEffects.Builder interactVibrations(boolean p0);
        io.papermc.paper.datacomponent.item.UseEffects.Builder speedMultiplier(float p0);
    }
}
