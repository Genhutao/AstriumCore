package org.bukkit.block;

public enum PistonMoveReaction {
    MOVE, BREAK, BLOCK, IGNORE, PUSH_ONLY;
    private int id = 0;
    private static java.util.Map<java.lang.Integer, org.bukkit.block.PistonMoveReaction> byId = null;
    public int getId() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.block.PistonMoveReaction getById(int p0) { throw new UnsupportedOperationException("stub"); }
}
