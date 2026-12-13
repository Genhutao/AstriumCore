package org.bukkit.entity;

public interface FishHook extends org.bukkit.entity.Projectile {
    int getMinWaitTime();
    void setMinWaitTime(int p0);
    int getMaxWaitTime();
    void setMaxWaitTime(int p0);
    void setWaitTime(int p0, int p1);
    int getMinLureTime();
    void setMinLureTime(int p0);
    int getMaxLureTime();
    void setMaxLureTime(int p0);
    void setLureTime(int p0, int p1);
    float getMinLureAngle();
    void setMinLureAngle(float p0);
    float getMaxLureAngle();
    void setMaxLureAngle(float p0);
    void setLureAngle(float p0, float p1);
    boolean getApplyLure();
    void setApplyLure(boolean p0);
    double getBiteChance();
    void setBiteChance(double p0) throws java.lang.IllegalArgumentException;
    boolean isInOpenWater();
    org.bukkit.entity.Entity getHookedEntity();
    void setHookedEntity(org.bukkit.entity.Entity p0);
    boolean pullHookedEntity();
    boolean isSkyInfluenced();
    void setSkyInfluenced(boolean p0);
    boolean isRainInfluenced();
    void setRainInfluenced(boolean p0);
    org.bukkit.entity.FishHook.HookState getState();
    int getWaitTime();
    void setWaitTime(int p0);
    int getTimeUntilBite();
    void setTimeUntilBite(int p0) throws java.lang.IllegalArgumentException;
    void resetFishingState();
    int retrieve(org.bukkit.inventory.EquipmentSlot p0);
    enum HookState {
        UNHOOKED, HOOKED_ENTITY, BOBBING;
    }
}
