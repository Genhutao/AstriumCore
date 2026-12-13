package org.bukkit.event.inventory;

public enum ClickType {
    LEFT, SHIFT_LEFT, RIGHT, SHIFT_RIGHT, WINDOW_BORDER_LEFT, WINDOW_BORDER_RIGHT, MIDDLE, NUMBER_KEY, DOUBLE_CLICK, DROP, CONTROL_DROP, CREATIVE, SWAP_OFFHAND, UNKNOWN;
    public boolean isKeyboardClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isMouseClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isCreativeAction() { throw new UnsupportedOperationException("stub"); }
    public boolean isRightClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isLeftClick() { throw new UnsupportedOperationException("stub"); }
    public boolean isShiftClick() { throw new UnsupportedOperationException("stub"); }
}
