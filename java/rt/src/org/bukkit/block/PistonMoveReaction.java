package org.bukkit.block;

/** Reactions in protocol order. Legacy integer lookups return null for unknown IDs. */
public enum PistonMoveReaction {
    MOVE, BREAK, BLOCK, IGNORE, PUSH_ONLY;

    private static final PistonMoveReaction[] REACTIONS = values();

    @Deprecated
    public int getId() {
        return ordinal();
    }

    @Deprecated
    public static PistonMoveReaction getById(int id) {
        return id < 0 || id >= REACTIONS.length ? null : REACTIONS[id];
    }
}
