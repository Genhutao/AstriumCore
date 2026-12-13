package io.papermc.paper.datacomponent.item;

public interface TooltipDisplay {
    static io.papermc.paper.datacomponent.item.TooltipDisplay.Builder tooltipDisplay() { throw new UnsupportedOperationException("stub"); }
    boolean hideTooltip();
    java.util.Set<io.papermc.paper.datacomponent.DataComponentType> hiddenComponents();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.TooltipDisplay> {
        io.papermc.paper.datacomponent.item.TooltipDisplay.Builder hideTooltip(boolean p0);
        io.papermc.paper.datacomponent.item.TooltipDisplay.Builder addHiddenComponents(io.papermc.paper.datacomponent.DataComponentType[] p0);
        io.papermc.paper.datacomponent.item.TooltipDisplay.Builder hiddenComponents(java.util.Set<io.papermc.paper.datacomponent.DataComponentType> p0);
    }
}
