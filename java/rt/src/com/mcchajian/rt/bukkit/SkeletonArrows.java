package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.entity.MobViews;
import com.mcchajian.rt.entity.WireEntityUuid;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** Mob arrows share the native arrow pool, but never borrow a player's identity or ammunition. */
public final class SkeletonArrows {
    private SkeletonArrows() {}

    // For normal mob arrows, the high word otherwise reserved for spectral glow
    // records the effect independently of a shooter's subsequent death or unload.
    static int kind(EntityType type) {
        return switch (type) {
            case SKELETON -> 0;
            case STRAY -> 1;
            case BOGGED -> 2;
            case PARCHED -> 3;
            default -> -1;
        };
    }

    static PotionEffect effect(int kind) {
        return switch (kind) {
            case 1 -> new PotionEffect(PotionEffectType.SLOWNESS, 600, 0);
            case 2 -> new PotionEffect(PotionEffectType.POISON, 100, 0);
            case 3 -> new PotionEffect(PotionEffectType.WEAKNESS, 600, 0);
            default -> null;
        };
    }

    static boolean validShot(double x, double y, double z, double vx, double vy, double vz, double damage) {
        return Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000 && Math.abs(y) <= 2048 &&
                Math.abs(vx) <= 16 && Math.abs(vy) <= 16 && Math.abs(vz) <= 16 &&
                damage >= 0 && damage <= 1_000_000;
    }

    public static int shoot(int dimension, int shooterWire, double x, double y, double z,
                            double vx, double vy, double vz, double damage) {
        if (dimension < 0 || dimension > 2 || shooterWire <= 0 || !validShot(x,y,z,vx,vy,vz,damage)) return 0;
        McWorld.requireEntityThread();
        var world = BukkitBridge.world(dimension);
        var shooter = MobViews.byUuid(world, WireEntityUuid.MOB.encode(shooterWire));
        if (shooter == null || shooter.isDead() || !shooter.isValid()) return 0;
        int effect = kind(shooter.getType());
        if (effect < 0) return 0;
        var bow = new ItemStack(Material.BOW);
        try (var proposal = ProjectileView.reserveMob(shooter, new Location(world, x, y, z),
                new Vector(vx, vy, vz), bow, damage, effect)) {
            if (proposal == null) return 0;
            var arrow = (Arrow) proposal.handle();
            var event = new EntityShootBowEvent(shooter, bow, new ItemStack(Material.ARROW),
                    arrow, EquipmentSlot.HAND, 1f, true);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
            // A replacement is already managed by its creator. Never publish the original as well.
            if (event.isCancelled() || event.getProjectile() != arrow || arrow.isDead() ||
                    !shooter.isValid() || !PlayerArrows.launchAllowed(arrow) ||
                    !shooter.isValid() || shooter.isDead() || !proposal.publish()) return 0;
            return arrow.getEntityId();
        }
    }

    public static Arrow source(World world, int wire) {
        if (!(world instanceof McWorld level)) return null;
        var view = ProjectileView.mobArrow(level, wire);
        return view == null ? null : (Arrow) view.handle();
    }

    /** Only invoked after a committed, damaging impact on a surviving target. */
    public static int apply(int wire, int targetWire) {
        if (wire <= 0 || targetWire <= 0) return 0;
        var view = ProjectileView.mobArrow(null, wire);
        if (view == null) return 0;
        var arrow = (Arrow) view.handle();
        int kind = view.tippedEffect();
        var next = effect(kind);
        if (next == null) return 0;
        var victim = PlayerArrows.target(arrow, targetWire);
        if (victim == null || (kind == 2 && Tag.ENTITY_TYPES_IGNORES_POISON_AND_REGEN.isTagged(victim.getType())))
            return 0;
        return PlayerArrows.applyEffect(arrow, victim, next) ? kind : 0;
    }
}
