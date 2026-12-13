package org.bukkit.entity;

public interface LivingEntity extends org.bukkit.attribute.Attributable, org.bukkit.entity.Damageable, org.bukkit.projectiles.ProjectileSource, io.papermc.paper.entity.Frictional {
    double getEyeHeight();
    double getEyeHeight(boolean p0);
    org.bukkit.Location getEyeLocation();
    java.util.List<org.bukkit.block.Block> getLineOfSight(java.util.Set<org.bukkit.Material> p0, int p1);
    org.bukkit.block.Block getTargetBlock(java.util.Set<org.bukkit.Material> p0, int p1);
    default org.bukkit.block.Block getTargetBlock(int p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.Block getTargetBlock(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1);
    default org.bukkit.block.BlockFace getTargetBlockFace(int p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.BlockFace getTargetBlockFace(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1);
    org.bukkit.block.BlockFace getTargetBlockFace(int p0, org.bukkit.FluidCollisionMode p1);
    default com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(int p0) { throw new UnsupportedOperationException("stub"); }
    com.destroystokyo.paper.block.TargetBlockInfo getTargetBlockInfo(int p0, com.destroystokyo.paper.block.TargetBlockInfo.FluidMode p1);
    default org.bukkit.entity.Entity getTargetEntity(int p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Entity getTargetEntity(int p0, boolean p1);
    default com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.util.RayTraceResult rayTraceEntities(int p0) { throw new UnsupportedOperationException("stub"); }
    com.destroystokyo.paper.entity.TargetEntityInfo getTargetEntityInfo(int p0, boolean p1);
    org.bukkit.util.RayTraceResult rayTraceEntities(int p0, boolean p1);
    java.util.List<org.bukkit.block.Block> getLastTwoTargetBlocks(java.util.Set<org.bukkit.Material> p0, int p1);
    default org.bukkit.block.Block getTargetBlockExact(int p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.Block getTargetBlockExact(int p0, org.bukkit.FluidCollisionMode p1);
    default org.bukkit.util.RayTraceResult rayTraceBlocks(double p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.util.RayTraceResult rayTraceBlocks(double p0, org.bukkit.FluidCollisionMode p1);
    int getRemainingAir();
    void setRemainingAir(int p0);
    int getMaximumAir();
    void setMaximumAir(int p0);
    org.bukkit.inventory.ItemStack getItemInUse();
    int getItemInUseTicks();
    void setItemInUseTicks(int p0);
    int getArrowCooldown();
    void setArrowCooldown(int p0);
    int getArrowsInBody();
    default void setArrowsInBody(int p0) { throw new UnsupportedOperationException("stub"); }
    void setArrowsInBody(int p0, boolean p1);
    default void setNextArrowRemoval(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getNextArrowRemoval() { throw new UnsupportedOperationException("stub"); }
    int getBeeStingerCooldown();
    void setBeeStingerCooldown(int p0);
    int getBeeStingersInBody();
    void setBeeStingersInBody(int p0);
    default void setNextBeeStingerRemoval(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getNextBeeStingerRemoval() { throw new UnsupportedOperationException("stub"); }
    int getMaximumNoDamageTicks();
    void setMaximumNoDamageTicks(int p0);
    double getLastDamage();
    void setLastDamage(double p0);
    int getNoDamageTicks();
    void setNoDamageTicks(int p0);
    int getNoActionTicks();
    void setNoActionTicks(int p0);
    org.bukkit.entity.Player getKiller();
    void setKiller(org.bukkit.entity.Player p0);
    default boolean addPotionEffect(org.bukkit.potion.PotionEffect p0) { throw new UnsupportedOperationException("stub"); }
    boolean addPotionEffect(org.bukkit.potion.PotionEffect p0, boolean p1);
    boolean addPotionEffects(java.util.Collection<org.bukkit.potion.PotionEffect> p0);
    boolean hasPotionEffect(org.bukkit.potion.PotionEffectType p0);
    org.bukkit.potion.PotionEffect getPotionEffect(org.bukkit.potion.PotionEffectType p0);
    void removePotionEffect(org.bukkit.potion.PotionEffectType p0);
    java.util.Collection<org.bukkit.potion.PotionEffect> getActivePotionEffects();
    boolean clearActivePotionEffects();
    boolean hasLineOfSight(org.bukkit.entity.Entity p0);
    boolean hasLineOfSight(org.bukkit.Location p0);
    boolean getRemoveWhenFarAway();
    void setRemoveWhenFarAway(boolean p0);
    org.bukkit.inventory.EntityEquipment getEquipment();
    void setCanPickupItems(boolean p0);
    boolean getCanPickupItems();
    boolean isLeashed();
    org.bukkit.entity.Entity getLeashHolder() throws java.lang.IllegalStateException;
    boolean setLeashHolder(org.bukkit.entity.Entity p0);
    boolean isGliding();
    void setGliding(boolean p0);
    boolean isSwimming();
    void setSwimming(boolean p0);
    boolean isRiptiding();
    void setRiptiding(boolean p0);
    boolean isSleeping();
    boolean isClimbing();
    void setAI(boolean p0);
    boolean hasAI();
    void attack(org.bukkit.entity.Entity p0);
    void swingMainHand();
    void swingOffHand();
    void playHurtAnimation(float p0);
    void setCollidable(boolean p0);
    boolean isCollidable();
    java.util.Set<java.util.UUID> getCollidableExemptions();
    <T extends java.lang.Object> T getMemory(org.bukkit.entity.memory.MemoryKey<T> p0);
    <T extends java.lang.Object> void setMemory(org.bukkit.entity.memory.MemoryKey<T> p0, T p1);
    org.bukkit.Sound getHurtSound();
    org.bukkit.Sound getDeathSound();
    org.bukkit.Sound getFallDamageSound(int p0);
    org.bukkit.Sound getFallDamageSoundSmall();
    org.bukkit.Sound getFallDamageSoundBig();
    org.bukkit.Sound getDrinkingSound(org.bukkit.inventory.ItemStack p0);
    org.bukkit.Sound getEatingSound(org.bukkit.inventory.ItemStack p0);
    boolean canBreatheUnderwater();
    org.bukkit.entity.EntityCategory getCategory();
    default int getArrowsStuck() { throw new UnsupportedOperationException("stub"); }
    default void setArrowsStuck(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getShieldBlockingDelay() { throw new UnsupportedOperationException("stub"); }
    default void setShieldBlockingDelay(int p0) { throw new UnsupportedOperationException("stub"); }
    float getSidewaysMovement();
    float getUpwardsMovement();
    float getForwardsMovement();
    void startUsingItem(org.bukkit.inventory.EquipmentSlot p0);
    void completeUsingActiveItem();
    org.bukkit.inventory.ItemStack getActiveItem();
    void clearActiveItem();
    int getActiveItemRemainingTime();
    void setActiveItemRemainingTime(int p0);
    boolean hasActiveItem();
    int getActiveItemUsedTime();
    org.bukkit.inventory.EquipmentSlot getActiveItemHand();
    default int getItemUseRemainingTime() { throw new UnsupportedOperationException("stub"); }
    default int getHandRaisedTime() { throw new UnsupportedOperationException("stub"); }
    default boolean isHandRaised() { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.inventory.EquipmentSlot getHandRaised() { throw new UnsupportedOperationException("stub"); }
    boolean isJumping();
    void setJumping(boolean p0);
    default void playPickupItemAnimation(org.bukkit.entity.Item p0) { throw new UnsupportedOperationException("stub"); }
    void playPickupItemAnimation(org.bukkit.entity.Item p0, int p1);
    float getHurtDirection();
    void setHurtDirection(float p0);
    default void swingHand(org.bukkit.inventory.EquipmentSlot p0) { throw new UnsupportedOperationException("stub"); }
    void knockback(double p0, double p1, double p2);
    void broadcastSlotBreak(org.bukkit.inventory.EquipmentSlot p0);
    void broadcastSlotBreak(org.bukkit.inventory.EquipmentSlot p0, java.util.Collection<org.bukkit.entity.Player> p1);
    org.bukkit.inventory.ItemStack damageItemStack(org.bukkit.inventory.ItemStack p0, int p1);
    void damageItemStack(org.bukkit.inventory.EquipmentSlot p0, int p1);
    float getBodyYaw();
    void setBodyYaw(float p0);
    boolean canUseEquipmentSlot(org.bukkit.inventory.EquipmentSlot p0);
    io.papermc.paper.world.damagesource.CombatTracker getCombatTracker();
    void setWaypointStyle(net.kyori.adventure.key.Key p0);
    void setWaypointColor(org.bukkit.Color p0);
    net.kyori.adventure.key.Key getWaypointStyle();
    org.bukkit.Color getWaypointColor();
}
