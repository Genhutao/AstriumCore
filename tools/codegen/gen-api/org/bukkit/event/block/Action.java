package org.bukkit.event.block;

public enum Action {
    LEFT_CLICK_BLOCK, RIGHT_CLICK_BLOCK, LEFT_CLICK_AIR, RIGHT_CLICK_AIR, PHYSICAL;
    public boolean isLeftClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isRightClick() { throw new UnsupportedOperationException("stub"); }
}
