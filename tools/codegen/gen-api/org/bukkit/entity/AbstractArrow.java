package org.bukkit.entity;

public interface AbstractArrow extends org.bukkit.entity.Projectile {
    int getKnockbackStrength();
    void setKnockbackStrength(int p0);
    double getDamage();
    void setDamage(double p0);
    int getPierceLevel();
    void setPierceLevel(int p0);
    boolean isCritical();
    void setCritical(boolean p0);
    boolean isInBlock();
    org.bukkit.block.Block getAttachedBlock();
    java.util.List<org.bukkit.block.Block> getAttachedBlocks();
    org.bukkit.entity.AbstractArrow.PickupStatus getPickupStatus();
    void setPickupStatus(org.bukkit.entity.AbstractArrow.PickupStatus p0);
    boolean isShotFromCrossbow();
    void setShotFromCrossbow(boolean p0);
    org.bukkit.inventory.ItemStack getItem();
    void setItem(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getWeapon();
    void setWeapon(org.bukkit.inventory.ItemStack p0);
    default org.bukkit.entity.AbstractArrow.PickupRule getPickupRule() { throw new UnsupportedOperationException("stub"); }
    default void setPickupRule(org.bukkit.entity.AbstractArrow.PickupRule p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.inventory.ItemStack getItemStack();
    void setItemStack(org.bukkit.inventory.ItemStack p0);
    void setLifetimeTicks(int p0);
    int getLifetimeTicks();
    org.bukkit.Sound getHitSound();
    void setHitSound(org.bukkit.Sound p0);
    void setShooter(org.bukkit.projectiles.ProjectileSource p0, boolean p1);
    enum PickupStatus {
        DISALLOWED, ALLOWED, CREATIVE_ONLY;
    }
    enum PickupRule {
        DISALLOWED, ALLOWED, CREATIVE_ONLY;
    }
}
