package org.bukkit.block.data.type;

public interface SculkShrieker extends org.bukkit.block.data.Waterlogged {
    boolean isCanSummon();
    void setCanSummon(boolean p0);
    boolean isShrieking();
    void setShrieking(boolean p0);
}
