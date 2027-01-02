package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.ItemComponentDefaults;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import java.util.EnumMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;

/** One pre-dispatch armor snapshot shared by player, mob, command and environmental damage. */
public final class PlayerProtection {
    private final McPlayer victim;
    private final CombatItem[] armor = new CombatItem[4];
    private final EntityDamageEvent event;
    private final boolean damageArmor, fire;
    private final double knockback;
    private double absorptionUsed, blocked;
    private final PlayerItemUse.Block shield;
    private int shieldFeedback;
    private long resolved;
    private boolean committed;

    static double attribute(McPlayer player, Attribute key) {
        var instance = player.getAttribute(key);
        return instance == null ? 0 : instance.getValue();
    }

    static PlayerInventoryImpl inventory(McPlayer player) {
        return (PlayerInventoryImpl) player.getInventory();
    }

    static int level(CombatItem item, Enchantment enchantment) {
        return item == null ? 0 : Math.clamp(item.before().getEnchantmentLevel(enchantment), 0, 255);
    }

    public static double armorReduction(double damage, double armor, double toughness, int breach) {
        if (damage <= 0 || armor <= 0) return 0;
        double defense = Math.clamp(armor - damage / (2 + toughness * 0.25), armor * 0.2, 20);
        return -damage * (defense / 25) * Math.max(0, 1 - 0.15 * breach);
    }

    // Vanilla 1.21.11 damage_type tags. Fall, fire, projectile and explosion
    // protections stack with generic Protection, then share the 20-point cap.
    public PlayerProtection(McPlayer victim, DamageSource source, DamageCause cause, double base,
                            int resistance, boolean critical, int breach, double impulse) {
        this((LivingEntity) victim, source, cause, base, resistance, critical, breach, impulse);
    }

    PlayerProtection(LivingEntity target, DamageSource source, DamageCause cause, double base,
                     int resistance, boolean critical, int breach, double impulse) {
        this.victim = target instanceof McPlayer player ? player : null;
        var key = source.getDamageType().getKey();
        String type = "minecraft".equals(key.getNamespace()) ? key.getKey() : "";
        damageArmor = switch (type) {
            case "on_fire", "in_wall", "cramming", "drown", "fly_into_wall", "generic", "wither",
                 "dragon_breath", "starve", "fall", "ender_pearl", "freeze", "stalagmite", "magic",
                 "indirect_magic", "out_of_world", "generic_kill", "sonic_boom", "outside_border" -> false;
            default -> true;
        };
        fire = switch (type) {
            case "in_fire", "campfire", "on_fire", "lava", "hot_floor", "unattributed_fireball", "fireball" -> true;
            default -> false;
        };
        final boolean projectile = switch (type) {
            case "arrow", "trident", "mob_projectile", "unattributed_fireball", "fireball", "wither_skull",
                    "thrown", "wind_charge" -> true;
            default -> false;
        };
        final boolean blast = switch (type) {
            case "fireworks", "explosion", "player_explosion", "bad_respawn_point" -> true;
            default -> false;
        };
        final boolean fall = "fall".equals(type) || "ender_pearl".equals(type) || "stalagmite".equals(type);
        final boolean effects = switch (type) {
            case "out_of_world", "generic_kill", "starve" -> false;
            default -> true;
        };
        final boolean helmetHit = switch (type) {
            case "falling_anvil", "falling_block", "falling_stalactite" -> true;
            default -> false;
        };
        double armorPoints = victim != null ? attribute(victim, Attribute.ARMOR) : switch (target.getType().name()) {
            case "ZOMBIE", "HUSK", "ZOMBIE_VILLAGER", "ZOMBIFIED_PIGLIN", "DROWNED" -> 2;
            case "WITHER" -> 4;
            case "SHULKER" -> target instanceof org.bukkit.entity.Shulker shell && shell.getPeek() == 0 ? 20 : 0;
            default -> 0;
        };
        double toughness = victim != null ? attribute(victim, Attribute.ARMOR_TOUGHNESS) : 0;
        double resistanceToKnockback = victim != null ? attribute(victim, Attribute.KNOCKBACK_RESISTANCE) : 0;
        int protection = 0;
        PlayerInventoryImpl defense = victim != null ? inventory(victim) : null;
        for (int i = 0; defense != null && i < armor.length; i++) {
            int slot = InventoryLayout.SLOT_BOOTS + i;
            CombatItem piece = defense.combatItem(slot);
            if (piece == null || piece.data().slot() != slot) continue;
            armor[i] = piece;
            armorPoints += piece.data().armor();
            toughness += piece.data().toughness();
            resistanceToKnockback += piece.data().knockbackResistance();
            protection += level(piece, Enchantment.PROTECTION);
            if (fire) protection += 2 * level(piece, Enchantment.FIRE_PROTECTION);
            if (projectile) protection += 2 * level(piece, Enchantment.PROJECTILE_PROTECTION);
            if (blast) protection += 2 * level(piece, Enchantment.BLAST_PROTECTION);
            if (fall) protection += 3 * level(piece, Enchantment.FEATHER_FALLING);
        }
        knockback = Math.clamp(impulse * Math.clamp(1 - resistanceToKnockback, 0, 1), 0, 3.2);
        final double points = damageArmor ? Math.clamp(armorPoints, 0, 30) : 0;
        final double hard = Math.clamp(toughness, 0, 20);
        if (effects && victim == null && resistance == 0)
            resistance = com.mcchajian.rt.entity.CombatMob.resistance(target);
        final int resist = effects ? Math.clamp(resistance, 0, 5) : 0;
        final int magic = effects && !"sonic_boom".equals(type) ? Math.clamp(protection, 0, 20) : 0;
        // /kill uses the current health as its base damage and bypasses defenses.
        final double absorption = victim == null || "generic_kill".equals(type) ? 0 : victim.getAbsorptionAmount();
        var functions = new EnumMap<DamageModifier, Function<Double, Double>>(DamageModifier.class);
        functions.put(DamageModifier.BASE, hit -> 0d);
        if (helmetHit && armor[InventoryLayout.SLOT_HELMET - InventoryLayout.SLOT_BOOTS] != null) {
            functions.put(DamageModifier.HARD_HAT, hit -> -Math.max(0, hit) * 0.25);
        }
        shield = victim != null && damageArmor ? victim.itemUse.block(source, type, projectile) : null;
        if (victim != null) {
            functions.put(DamageModifier.BLOCKING, shield == null ? hit -> 0d : hit -> -Math.max(0, hit));
        }
        functions.put(DamageModifier.ARMOR, hit -> armorReduction(hit, points, hard, breach));
        functions.put(DamageModifier.RESISTANCE, hit -> -Math.max(0, hit) * (resist / 5d));
        functions.put(DamageModifier.MAGIC, hit -> -Math.max(0, hit) * (magic / 25d));
        functions.put(DamageModifier.ABSORPTION, hit -> -Math.min(absorption, Math.max(0, hit)));
        var amounts = new EnumMap<DamageModifier, Double>(DamageModifier.class);
        amounts.put(DamageModifier.BASE, base);
        double current = base;
        for (var step : functions.entrySet()) {
            if (step.getKey() == DamageModifier.BASE) continue;
            double reduction = step.getValue().apply(current);
            amounts.put(step.getKey(), reduction);
            current += reduction;
        }
        var actor = source.getDirectEntity() != null ? source.getDirectEntity() : source.getCausingEntity();
        event = actor != null ? new EntityDamageByEntityEvent(actor, target, cause,
                source, amounts, functions, critical)
                : new EntityDamageEvent(target, cause, source, amounts, functions);
    }

    public EntityDamageEvent event() { return event; }

    public boolean accept() {
        double damage = event.getFinalDamage();
        double absorbed = Math.max(0, -event.getDamage(DamageModifier.ABSORPTION));
        blocked = shield == null ? 0 : Math.max(0, -event.getDamage(DamageModifier.BLOCKING));
        if (event.isCancelled() || !Float.isFinite((float) damage) || !Double.isFinite(absorbed)
                || !Double.isFinite(blocked)
                || !((victim == null ? 0 : victim.getAbsorptionAmount()) >= absorbed)) return false;
        // Both a raised shield and absorption can intercept a positive hit.
        // A plugin setting base damage to zero must still veto the attack.
        if (!((float) damage > 0 || (damage == 0 && (absorbed > 0 || blocked > 0) &&
                event.getDamage() > 0))) return false;
        absorptionUsed = absorbed;
        // Low 32 bits hold the exact float damage passed to the native combat
        // pool. Bit 32 permits a fully intercepted hit, bits 33+ hold the impulse.
        resolved = Integer.toUnsignedLong(Float.floatToRawIntBits((float) damage))
                | (damage == 0 ? 1L << 32 : 0)
                | (fullyBlocked() ? 0L : Math.round(knockback * 1000) << 33);
        return true;
    }

    public long resolution() { return resolved; }
    private boolean fullyBlocked() {
        return blocked > 0 && blocked >= event.getDamage() && event.getFinalDamage() == 0;
    }
    public int shieldFeedback() { return shieldFeedback; }

    public boolean applied() {
        if (committed) throw new IllegalStateException("Player hit already applied");
        committed = true;
        if (victim == null) return false;
        victim.setLastDamageCause(event);
        if (absorptionUsed > 0) victim.consumeAbsorption(absorptionUsed);
        boolean changed = false;
        if (shield != null && blocked > 0) {
            int result = victim.itemUse.apply(shield, blocked);
            changed = (result & 1) != 0;
            if (fullyBlocked()) shieldFeedback = 0x10 | (result & 0x20);
        }
        if (event.getFinalDamage() > 0) {
            TrialEffects.hurt(victim);
            if (event instanceof EntityDamageByEntityEvent attack &&
                    attack.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK &&
                    attack.getDamager().getType() == org.bukkit.entity.EntityType.WITHER_SKELETON)
                WitherSkeletonRules.onStrike(victim);
        }
        double unblocked = event.getDamage() - blocked;
        if (!damageArmor || !(unblocked > 0)) return changed;
        int amount = Math.max(1, (int) (unblocked / 4));
        for (CombatItem piece : armor) {
            if (piece == null || (fire && piece.before().getType().name().startsWith("NETHERITE_"))) continue;
            if (wear(victim, piece, amount, true)) changed = true;
        }
        return changed;
    }

    static boolean wear(McPlayer player, CombatItem item, int requested, boolean armor) {
        return wearOutcome(player, item, requested, armor) != 0;
    }

    /** 0 unchanged, 1 durability committed, 2 broken, 3 replaced by listener. */
    static int wearOutcome(McPlayer player, CombatItem item, int requested, boolean armor) {
        var replacement = preparedWear(player, item, requested, armor);
        if (replacement == item.before()) return 0;
        if (!inventory(player).publishCombatWear(item, replacement)) return 3;
        if (replacement == null) broken(player, item);
        return replacement == null ? 2 : 1;
    }

    /** Charge a confirmed break without ever transferring wear to a listener's replacement. */
    public static void miningWear(McPlayer player, PlayerInventoryImpl.MiningHand capture, int amount) {
        var inventory = inventory(player);
        var tool = inventory.currentMiningTool(capture);
        if (tool == null) return;
        var world = player.getWorld();
        try {
            var next = preparedWear(player, tool, amount, false);
            if (next == tool.before() || !player.isOnline() || player.getGameMode() != GameMode.SURVIVAL ||
                    player.getWorld() != world || inventory(player) != inventory) return;
            if (inventory.commitMiningWear(capture, tool, next) && next == null) broken(player, tool);
        } finally {
            // Send the authoritative contents even for Unbreaking or a veto.
            // A newer client hotbar selection may still be queued behind this break.
            if (player.isOnline()) {
                if (inventory(player) == inventory) player.requestMiningSync(tool.index());
                else player.updateInventory();
            }
        }
    }

    static void broken(McPlayer player, CombatItem item) {
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(new PlayerItemBreakEvent(player, item.before().clone()));
    }

    /** Identity means unchanged. Null means break only after the surrounding transaction succeeds. */
    static org.bukkit.inventory.ItemStack preparedWear(McPlayer player, CombatItem item,
                                                        int requested, boolean armor) {
        var before = item.before();
        if (requested <= 0 || player.getGameMode() == GameMode.CREATIVE) return before;
        int limit = ItemComponentDefaults.maxDamage(before.getType());
        if (limit <= 0 || (before.hasItemMeta() && before.getItemMeta().isUnbreakable())) return before;
        int unbreaking = level(item, Enchantment.UNBREAKING);
        int wear = requested;
        if (unbreaking != 0) {
            wear = 0;
            var random = ThreadLocalRandom.current();
            // Bound work even for untrusted plugin damage values.
            int rolls = Math.min(requested, limit);
            for (int i = 0; i < rolls; i++) {
                if ((armor && random.nextFloat() < 0.6f) || random.nextInt(unbreaking + 1) == 0) wear++;
            }
            if (wear == 0) return before;
        }
        var damage = new PlayerItemDamageEvent(player, before.clone(), wear, requested);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(damage);
        if (damage.isCancelled() || damage.getDamage() <= 0) return before;
        long next = (long) before.getDurability() + damage.getDamage();
        boolean broken = next >= limit;
        var replacement = broken ? null : before.clone();
        if (replacement != null) replacement.setDurability((short) next);
        return replacement;
    }
}
