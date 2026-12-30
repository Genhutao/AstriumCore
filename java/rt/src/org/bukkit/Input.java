package org.bukkit;

/** Snapshot of the movement keys in a player input packet. */
public interface Input {
    boolean isForward();
    boolean isBackward();
    boolean isLeft();
    boolean isRight();
    boolean isJump();
    boolean isSneak();
    boolean isSprint();
}
