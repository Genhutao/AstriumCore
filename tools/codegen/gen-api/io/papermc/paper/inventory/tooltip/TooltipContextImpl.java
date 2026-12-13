package io.papermc.paper.inventory.tooltip;

record TooltipContextImpl(boolean isAdvanced, boolean isCreative) implements io.papermc.paper.inventory.tooltip.TooltipContext {
    public io.papermc.paper.inventory.tooltip.TooltipContext asCreative() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.inventory.tooltip.TooltipContext asAdvanced() { throw new UnsupportedOperationException("stub"); }
    public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public final int hashCode() { throw new UnsupportedOperationException("stub"); }
    public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
}
