package io.papermc.paper.inventory.tooltip;

public interface TooltipContext {
    static io.papermc.paper.inventory.tooltip.TooltipContext create(boolean p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.inventory.tooltip.TooltipContext create() { throw new UnsupportedOperationException("stub"); }
    boolean isAdvanced();
    boolean isCreative();
    io.papermc.paper.inventory.tooltip.TooltipContext asAdvanced();
    io.papermc.paper.inventory.tooltip.TooltipContext asCreative();
}
