package org.bukkit.projectiles;

public interface ProjectileSource {
    default <T extends org.bukkit.entity.Projectile> T launchProjectile(java.lang.Class<? extends T> p0) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Projectile> T launchProjectile(java.lang.Class<? extends T> p0, org.bukkit.util.Vector p1) { throw new UnsupportedOperationException("stub"); }
    <T extends org.bukkit.entity.Projectile> T launchProjectile(java.lang.Class<? extends T> p0, org.bukkit.util.Vector p1, java.util.function.Consumer<? super T> p2);
}
