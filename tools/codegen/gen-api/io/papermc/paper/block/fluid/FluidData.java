package io.papermc.paper.block.fluid;

public interface FluidData extends java.lang.Cloneable {
    org.bukkit.Fluid getFluidType();
    io.papermc.paper.block.fluid.FluidData clone();
    org.bukkit.util.Vector computeFlowDirection(org.bukkit.Location p0);
    int getLevel();
    float computeHeight(org.bukkit.Location p0);
    boolean isSource();
}
