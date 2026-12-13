package org.bukkit.block.data.type;

public interface CreakingHeart extends org.bukkit.block.data.Orientable {
    default boolean isActive() { throw new UnsupportedOperationException("stub"); }
    default void setActive(boolean p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.data.type.CreakingHeart.State getCreakingHeartState();
    void setCreakingHeartState(org.bukkit.block.data.type.CreakingHeart.State p0);
    boolean isNatural();
    void setNatural(boolean p0);
    enum State {
        UPROOTED, DORMANT, AWAKE;
    }
}
