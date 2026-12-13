package org.bukkit.material;

public class Gate extends org.bukkit.material.MaterialData implements org.bukkit.material.Directional, org.bukkit.material.Openable {
    private static final byte OPEN_BIT = 4;
    private static final byte DIR_BIT = 3;
    private static final byte GATE_SOUTH = 0;
    private static final byte GATE_WEST = 1;
    private static final byte GATE_NORTH = 2;
    private static final byte GATE_EAST = 3;
    public Gate() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public void setFacingDirection(org.bukkit.block.BlockFace p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockFace getFacing() { throw new UnsupportedOperationException("stub"); }
    public boolean isOpen() { throw new UnsupportedOperationException("stub"); }
    public void setOpen(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.material.Gate clone() { throw new UnsupportedOperationException("stub"); }
}
