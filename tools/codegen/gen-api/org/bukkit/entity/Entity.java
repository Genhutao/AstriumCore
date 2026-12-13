package org.bukkit.entity;

public interface Entity extends org.bukkit.metadata.Metadatable, org.bukkit.command.CommandSender, org.bukkit.Nameable, org.bukkit.persistence.PersistentDataHolder, net.kyori.adventure.text.event.HoverEventSource<net.kyori.adventure.text.event.HoverEvent.ShowEntity>, net.kyori.adventure.sound.Sound.Emitter, io.papermc.paper.datacomponent.DataComponentView {
    org.bukkit.Location getLocation();
    org.bukkit.Location getLocation(org.bukkit.Location p0);
    void setVelocity(org.bukkit.util.Vector p0);
    org.bukkit.util.Vector getVelocity();
    double getHeight();
    double getWidth();
    org.bukkit.util.BoundingBox getBoundingBox();
    boolean isOnGround();
    boolean isInWater();
    org.bukkit.World getWorld();
    void setRotation(float p0, float p1);
    default boolean teleport(org.bukkit.Location p0, io.papermc.paper.entity.TeleportFlag[] p1) { throw new UnsupportedOperationException("stub"); }
    boolean teleport(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1, io.papermc.paper.entity.TeleportFlag[] p2);
    void lookAt(double p0, double p1, double p2, io.papermc.paper.entity.LookAnchor p3);
    default void lookAt(io.papermc.paper.math.Position p0, io.papermc.paper.entity.LookAnchor p1) { throw new UnsupportedOperationException("stub"); }
    boolean teleport(org.bukkit.Location p0);
    boolean teleport(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1);
    boolean teleport(org.bukkit.entity.Entity p0);
    boolean teleport(org.bukkit.entity.Entity p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1);
    default java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0, io.papermc.paper.entity.TeleportFlag[] p1) { throw new UnsupportedOperationException("stub"); }
    java.util.concurrent.CompletableFuture<java.lang.Boolean> teleportAsync(org.bukkit.Location p0, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause p1, io.papermc.paper.entity.TeleportFlag[] p2);
    java.util.List<org.bukkit.entity.Entity> getNearbyEntities(double p0, double p1, double p2);
    int getEntityId();
    int getFireTicks();
    int getMaxFireTicks();
    void setFireTicks(int p0);
    void setVisualFire(boolean p0);
    void setVisualFire(net.kyori.adventure.util.TriState p0);
    boolean isVisualFire();
    net.kyori.adventure.util.TriState getVisualFire();
    int getFreezeTicks();
    int getMaxFreezeTicks();
    void setFreezeTicks(int p0);
    boolean isFrozen();
    void setInvisible(boolean p0);
    boolean isInvisible();
    void setNoPhysics(boolean p0);
    boolean hasNoPhysics();
    boolean isFreezeTickingLocked();
    void lockFreezeTicks(boolean p0);
    void remove();
    boolean isDead();
    boolean isValid();
    org.bukkit.Server getServer();
    boolean isPersistent();
    void setPersistent(boolean p0);
    org.bukkit.entity.Entity getPassenger();
    boolean setPassenger(org.bukkit.entity.Entity p0);
    java.util.List<org.bukkit.entity.Entity> getPassengers();
    boolean addPassenger(org.bukkit.entity.Entity p0);
    boolean removePassenger(org.bukkit.entity.Entity p0);
    boolean isEmpty();
    boolean eject();
    org.bukkit.inventory.ItemStack getPickItemStack();
    float getFallDistance();
    void setFallDistance(float p0);
    void setLastDamageCause(org.bukkit.event.entity.EntityDamageEvent p0);
    org.bukkit.event.entity.EntityDamageEvent getLastDamageCause();
    java.util.UUID getUniqueId();
    int getTicksLived();
    void setTicksLived(int p0);
    void playEffect(org.bukkit.EntityEffect p0);
    org.bukkit.entity.EntityType getType();
    org.bukkit.Sound getSwimSound();
    org.bukkit.Sound getSwimSplashSound();
    org.bukkit.Sound getSwimHighSpeedSplashSound();
    boolean isInsideVehicle();
    boolean leaveVehicle();
    org.bukkit.entity.Entity getVehicle();
    void setCustomNameVisible(boolean p0);
    boolean isCustomNameVisible();
    void setVisibleByDefault(boolean p0);
    boolean isVisibleByDefault();
    java.util.Set<org.bukkit.entity.Player> getTrackedBy();
    boolean isTrackedBy(org.bukkit.entity.Player p0);
    void setGlowing(boolean p0);
    boolean isGlowing();
    void setInvulnerable(boolean p0);
    boolean isInvulnerable();
    boolean isSilent();
    void setSilent(boolean p0);
    boolean hasGravity();
    void setGravity(boolean p0);
    int getPortalCooldown();
    void setPortalCooldown(int p0);
    java.util.Set<java.lang.String> getScoreboardTags();
    boolean addScoreboardTag(java.lang.String p0);
    boolean removeScoreboardTag(java.lang.String p0);
    org.bukkit.block.PistonMoveReaction getPistonMoveReaction();
    org.bukkit.block.BlockFace getFacing();
    org.bukkit.entity.Pose getPose();
    boolean isSneaking();
    void setSneaking(boolean p0);
    default void setPose(org.bukkit.entity.Pose p0) { throw new UnsupportedOperationException("stub"); }
    void setPose(org.bukkit.entity.Pose p0, boolean p1);
    boolean hasFixedPose();
    org.bukkit.entity.SpawnCategory getSpawnCategory();
    boolean isInWorld();
    java.lang.String getAsString();
    org.bukkit.entity.EntitySnapshot createSnapshot();
    org.bukkit.entity.Entity copy();
    org.bukkit.entity.Entity copy(org.bukkit.Location p0);
    org.bukkit.entity.Entity.Spigot spigot();
    net.kyori.adventure.text.Component teamDisplayName();
    default net.kyori.adventure.text.event.HoverEvent<net.kyori.adventure.text.event.HoverEvent.ShowEntity> asHoverEvent(java.util.function.UnaryOperator<net.kyori.adventure.text.event.HoverEvent.ShowEntity> p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Location getOrigin();
    boolean fromMobSpawner();
    default org.bukkit.Chunk getChunk() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason getEntitySpawnReason();
    boolean isUnderWater();
    boolean isInRain();
    default boolean isInBubbleColumn() { throw new UnsupportedOperationException("stub"); }
    default boolean isInWaterOrRain() { throw new UnsupportedOperationException("stub"); }
    default boolean isInWaterOrBubbleColumn() { throw new UnsupportedOperationException("stub"); }
    default boolean isInWaterOrRainOrBubbleColumn() { throw new UnsupportedOperationException("stub"); }
    boolean isInLava();
    boolean isTicking();
    java.util.Set<org.bukkit.entity.Player> getTrackedPlayers();
    default boolean spawnAt(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    boolean spawnAt(org.bukkit.Location p0, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p1);
    boolean isInPowderedSnow();
    double getX();
    double getY();
    double getZ();
    float getPitch();
    float getYaw();
    boolean collidesAt(org.bukkit.Location p0);
    boolean wouldCollideUsing(org.bukkit.util.BoundingBox p0);
    io.papermc.paper.threadedregions.scheduler.EntityScheduler getScheduler();
    java.lang.String getScoreboardEntryName();
    void broadcastHurtAnimation(java.util.Collection<org.bukkit.entity.Player> p0);
    public class Spigot extends org.bukkit.command.CommandSender.Spigot { }
}
