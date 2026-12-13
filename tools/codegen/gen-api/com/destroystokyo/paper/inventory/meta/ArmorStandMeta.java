package com.destroystokyo.paper.inventory.meta;

public interface ArmorStandMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean isInvisible();
    boolean hasNoBasePlate();
    boolean shouldShowArms();
    boolean isSmall();
    boolean isMarker();
    void setInvisible(boolean p0);
    void setNoBasePlate(boolean p0);
    void setShowArms(boolean p0);
    void setSmall(boolean p0);
    void setMarker(boolean p0);
}
