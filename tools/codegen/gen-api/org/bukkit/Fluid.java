package org.bukkit;

public interface Fluid extends org.bukkit.util.OldEnum<org.bukkit.Fluid>, org.bukkit.Keyed {
    org.bukkit.Fluid EMPTY = null;
    org.bukkit.Fluid FLOWING_LAVA = null;
    org.bukkit.Fluid FLOWING_WATER = null;
    org.bukkit.Fluid LAVA = null;
    org.bukkit.Fluid WATER = null;
    static org.bukkit.Fluid getFluid(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.Fluid valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.Fluid[] values() { throw new UnsupportedOperationException("stub"); }
}
