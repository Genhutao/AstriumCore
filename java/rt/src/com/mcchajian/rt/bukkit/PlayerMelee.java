package com.mcchajian.rt.bukkit;

import static com.mcchajian.rt.bukkit.PlayerProtection.*;
import com.destroystokyo.paper.event.player.PlayerAttackEntityCooldownResetEvent;
import com.mcchajian.rt.inventory.CombatEquipmentData;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;

/**
 * One host-thread melee attempt. The JNI caller owns this object only while
 * it checks the native participant slots and commits health. No equipment,
 * absorption or cooldown changes are published for a rejected attempt.
 */
public final class PlayerMelee {
    /**
     * Player.canHarmPlayer(other) uses the other player's active scoreboard.
     * Damage calls this with the attacker as board owner. Arrow contact uses
     * the target's board before ProjectileHitEvent, then checks damage again.
     */
    public static boolean permitsFriendlyFire(McPlayer boardOwner, McPlayer other) {
        var team = boardOwner.getScoreboard().getEntryTeam(boardOwner.getName());
        return team == null || team.allowFriendlyFire() || !team.hasEntry(other.getName());
    }

    private final McPlayer attacker;
    private final LivingEntity victim;
    private final CombatItem weapon;
    private final PlayerProtection defense;
    private final float strength;
    private MobDeath pendingDeath;
    private boolean projectile;

    /** Projectile hits share defense, death and rewards, without resetting the melee cooldown. */
    PlayerMelee(LivingEntity victim, McPlayer attacker, org.bukkit.entity.Projectile missile, int resistance) {
        this(victim, attacker, missile, resistance, 0);
    }

    PlayerMelee(LivingEntity victim, McPlayer attacker, org.bukkit.entity.Projectile missile, int resistance,
                int part) {
        this.attacker = attacker;
        this.victim = victim;
        this.weapon = null;
        this.strength = 0;
        this.projectile = true;
        var source = DamageSource.builder(missile instanceof org.bukkit.entity.AbstractArrow
                        ? DamageType.ARROW : DamageType.THROWN)
                .withCausingEntity(attacker).withDirectEntity(missile).build();
        int base;
        boolean critical = false;
        double impulse = .4;
        if (missile instanceof org.bukkit.entity.AbstractArrow arrow) {
            base = (int) Math.ceil(arrow.getDamage() * arrow.getVelocity().length());
            critical = arrow.isCritical();
            if (critical) base += java.util.concurrent.ThreadLocalRandom.current().nextInt(base / 2 + 2);
            impulse += arrow.getKnockbackStrength() * .6;
        } else {
            base = missile instanceof org.bukkit.entity.Snowball &&
                    victim.getType() == org.bukkit.entity.EntityType.BLAZE ? 3 : 0;
        }
        defense = new PlayerProtection(victim, source, DamageCause.PROJECTILE, damageAtPart(part, base),
                resistance, critical, 0, impulse);
    }

    public PlayerMelee(McPlayer victim, McPlayer attacker, int flags, int attackBonus, int resistance) {
        this((LivingEntity) victim, attacker, flags, attackBonus, resistance);
    }

    public PlayerMelee(LivingEntity victim, McPlayer attacker, int flags, int attackBonus, int resistance) {
        this(victim, attacker, flags, attackBonus, resistance, 0);
    }

    public PlayerMelee(LivingEntity victim, McPlayer attacker, int flags, int attackBonus, int resistance, int part) {
        this.attacker = attacker;
        this.victim = victim;
        this.weapon = inventory(attacker).combatItem(-1);
        CombatEquipmentData main = weapon != null ? weapon.data() : CombatEquipmentData.at(null, -1);
        this.strength = attacker.getCooledAttackStrength(0.5f);
        boolean sprinting = (flags & 1) != 0 || attacker.isSprinting();
        boolean strong = strength > 0.9f;
        boolean critical = strong && (flags & 2) != 0 && !sprinting && !attacker.isInsideVehicle();
        double base = Math.clamp(attribute(attacker, Attribute.ATTACK_DAMAGE)
                + main.attackDamage() + attackBonus, 0, 2048);
        base *= (0.2 + 0.8 * strength * strength) * (critical ? 1.5 : 1);
        int sharpness = level(weapon, Enchantment.SHARPNESS);
        if (sharpness != 0) base += (0.5 + sharpness * 0.5) * strength;
        if (weapon != null && !(victim instanceof McPlayer)) {
            base += 2.5 * strength * bonusLevels(weapon, victim);
        }
        int breach = level(weapon, Enchantment.BREACH);
        double extra = attribute(attacker, Attribute.ATTACK_KNOCKBACK) + level(weapon, Enchantment.KNOCKBACK)
                + (strong && sprinting ? 1 : 0);
        var source = DamageSource.builder(DamageType.PLAYER_ATTACK)
                .withCausingEntity(attacker).withDirectEntity(attacker).build();
        defense = new PlayerProtection(victim, source, DamageCause.ENTITY_ATTACK, damageAtPart(part, base),
                resistance, critical, breach, 0.4 + 0.5 * extra);
    }

    /** Part zero is the legacy path. The new host sends a body hit as part three.
     * Scale before dispatch so a listener's replacement damage is not scaled again. */
    static double damageAtPart(int part, double raw) {
        if (part == 0) return raw;
        if (part < 1 || part > 8 || !Double.isFinite(raw) || raw <= 0) return 0;
        double amount = part == 1 ? raw : raw * .25 + Math.min(raw, 1);
        return amount < .01f ? 0 : amount;
    }

    // minecraft:entity_type/sensitive_to_{smite,bane_of_arthropods,impaling}, 1.21.11.
    // The zombie nautilus occurs in both undead and aquatic.
    private static int bonusLevels(CombatItem weapon, LivingEntity victim) {
        return switch (victim.getType().name()) {
            case "SKELETON", "STRAY", "WITHER_SKELETON", "SKELETON_HORSE", "BOGGED", "PARCHED",
                 "ZOMBIE_HORSE", "CAMEL_HUSK", "ZOMBIE", "ZOMBIE_VILLAGER", "ZOMBIFIED_PIGLIN",
                 "ZOGLIN", "DROWNED", "HUSK", "WITHER", "PHANTOM" -> level(weapon, Enchantment.SMITE);
            case "BEE", "ENDERMITE", "SILVERFISH", "SPIDER", "CAVE_SPIDER" ->
                    level(weapon, Enchantment.BANE_OF_ARTHROPODS);
            case "TURTLE", "AXOLOTL", "GUARDIAN", "ELDER_GUARDIAN", "COD", "PUFFERFISH", "SALMON",
                 "TROPICAL_FISH", "DOLPHIN", "SQUID", "GLOW_SQUID", "TADPOLE", "NAUTILUS" ->
                    level(weapon, Enchantment.IMPALING);
            case "ZOMBIE_NAUTILUS" -> level(weapon, Enchantment.IMPALING) + level(weapon, Enchantment.SMITE);
            default -> 0;
        };
    }

    public EntityDamageByEntityEvent event() { return (EntityDamageByEntityEvent) defense.event(); }
    public boolean accept() { return defense.accept(); }
    public long resolution() { return defense.resolution(); }

    public byte[] mobDeath(int dimension, int lootContext, boolean loot, boolean hostile,
                           boolean xpCapacity, int[] fallback) {
        if (victim instanceof McPlayer || pendingDeath != null) throw new IllegalStateException("Invalid death target");
        pendingDeath = new MobDeath(event(), dimension, lootContext, loot, hostile, xpCapacity, fallback);
        return pendingDeath.resolution();
    }

    /** Only called after the host removed the mob and committed the lethal hit. */
    public boolean publishMobDeath() {
        var death = pendingDeath;
        if (death == null) return false;
        pendingDeath = null;
        death.publish();
        return true;
    }

    /** Bits 0/1 sync the defender/attacker, 2/3 select critical/strong audio. */
    public int applied() {
        int result = defense.applied() ? 1 : 0;
        result |= defense.shieldFeedback();
        if (projectile) {
            if ((result & 0x10) == 0 && event().getDamager() instanceof org.bukkit.entity.AbstractArrow arrow) {
                if (victim instanceof McPlayer player && !player.isDead() && arrow.getFireTicks() > 0)
                    PlayerArrows.ignite(arrow,player);
                if (arrow instanceof org.bukkit.entity.SpectralArrow spectral &&
                        PlayerArrows.illuminate(spectral,victim)) result |= 0x40;
            }
            return result;
        }
        if (event().isCritical()) result |= 4;
        if (strength > 0.9f) result |= 8;
        var reset = new PlayerAttackEntityCooldownResetEvent(attacker, victim, attacker.getAttackCooldown());
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(reset);
        if (!reset.isCancelled()) attacker.resetCooldown();
        if ((result & 0x10) == 0 && weapon != null && wear(attacker, weapon, weapon.data().wear(), false)) result |= 2;
        return result;
    }
}
