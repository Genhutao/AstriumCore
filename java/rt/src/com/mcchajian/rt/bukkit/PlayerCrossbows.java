package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import io.papermc.paper.event.entity.EntityLoadCrossbowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import static io.papermc.paper.datacomponent.DataComponentTypes.CHARGED_PROJECTILES;
import static io.papermc.paper.datacomponent.DataComponentTypes.INTANGIBLE_PROJECTILE;

/** Held use loads ammunition. A subsequent use spends the stored volley, not another arrow. */
final class PlayerCrossbows {
    private PlayerCrossbows() {}

    static List<ItemStack> loaded(CombatItem item) {
        var charges = item.before().getData(CHARGED_PROJECTILES);
        return charges == null ? List.of() : charges.projectiles();
    }

    static int chargeTicks(CombatItem bow) {
        return Math.max(1, 25 - 5 * PlayerProtection.level(bow, Enchantment.QUICK_CHARGE));
    }

    static void sound(McPlayer player, CombatItem item, int ticks, int duration) {
        int quick = PlayerProtection.level(item, Enchantment.QUICK_CHARGE);
        final Sound sound;
        if (ticks == (duration + 4) / 5) {
            sound = switch (quick) {
                case 0 -> Sound.ITEM_CROSSBOW_LOADING_START;
                case 1 -> Sound.ITEM_CROSSBOW_QUICK_CHARGE_1;
                case 2 -> Sound.ITEM_CROSSBOW_QUICK_CHARGE_2;
                default -> Sound.ITEM_CROSSBOW_QUICK_CHARGE_3;
            };
        } else if (quick == 0 && ticks == (duration + 1) / 2) {
            sound = Sound.ITEM_CROSSBOW_LOADING_MIDDLE;
        } else return;
        player.getWorld().playSound(player.getLocation(), sound, SoundCategory.PLAYERS, .5f, 1f);
    }

    static CombatItem load(McPlayer player, CombatItem bow, EquipmentSlot hand,
                           GameMode mode, McWorld world, BooleanSupplier current) {
        if (!PlayerArrows.ready(player, world, mode) || !current.getAsBoolean()) return null;
        var event = new EntityLoadCrossbowEvent(player, bow.before().clone(), hand);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || !current.getAsBoolean()) return null;
        var inventory = PlayerProtection.inventory(player);
        var ammo = PlayerArrows.choose(player, bow, inventory);
        boolean creative = mode == GameMode.CREATIVE;
        if (!creative && ammo == null) return null;
        boolean consume = !creative && event.shouldConsumeItem();
        int count = PlayerProtection.level(bow, Enchantment.MULTISHOT) == 0 ? 1 : 3;
        var charges = new ArrayList<ItemStack>(count);
        for (int i = 0; i < count; ++i) {
            var arrow = new ItemStack(ammo == null ? Material.ARROW : ammo.before().getType(), 1);
            // This marker belongs to the arrow, not the player holding the weapon.
            // A transfer or relog must not turn a free projectile into a paid one.
            if (!consume || i > 0) arrow.setData(INTANGIBLE_PROJECTILE);
            charges.add(arrow);
        }
        var replacement = bow.before().clone();
        replacement.setData(CHARGED_PROJECTILES, ChargedProjectiles.chargedProjectiles(charges));
        if (!PlayerArrows.ready(player, world, mode) || !current.getAsBoolean() ||
                !inventory.commitBow(bow, ammo, consume, replacement, () -> true)) return null;
        world.playSound(player.getLocation(), Sound.ITEM_CROSSBOW_LOADING_END, SoundCategory.PLAYERS, 1f, 1f);
        return new CombatItem(bow.index(), replacement.clone());
    }

    private static boolean publish(List<ProjectileView> volley) {
        int published = 0;
        try {
            for (var arrow : volley) {
                if (!arrow.publish()) return false;
                published++;
            }
            return true;
        } finally {
            // No callbacks, network publication or physics run inside the inventory commit.
            if (published < volley.size()) {
                for (int i = 0; i < published; ++i) volley.get(i).handle().remove();
            }
        }
    }

    static boolean fire(McPlayer player, CombatItem bow, EquipmentSlot hand, GameMode mode,
                        List<ItemStack> charges, float yaw, float pitch) {
        if (!(player.getWorld() instanceof McWorld world) || !PlayerArrows.ready(player, world, mode)
                || charges.isEmpty() || charges.size() > 3) return false;
        for (var ammo : charges) {
            var material = ammo.getType();
            if (material != Material.ARROW && material != Material.SPECTRAL_ARROW) return false;
            var plain = new ItemStack(material);
            // The item codec can preserve more ammunition than the simulator can fire.
            var check = ammo.clone();
            check.unsetData(INTANGIBLE_PROJECTILE);
            if (!plain.equals(check)) return false;
        }
        int pierce = Math.min(127, PlayerProtection.level(bow, Enchantment.PIERCING));
        var inventory = PlayerProtection.inventory(player);
        var eye = player.getEyeLocation().subtract(0, .1, 0);
        if (Float.isFinite(yaw) && Float.isFinite(pitch)) {
            eye.setYaw(yaw);
            eye.setPitch(pitch);
        }
        double angle = Math.toRadians(eye.getYaw());
        var right = new Vector(-Math.cos(angle), 0, -Math.sin(angle));
        var forward = eye.getDirection();
        var plugins = BukkitBridge.pluginManager();
        var reserved = new ArrayList<ProjectileView>(charges.size());
        var volley = new ArrayList<ProjectileView>(charges.size());
        var spent = bow.before().clone();
        spent.resetData(CHARGED_PROJECTILES);
        var wear = new CombatItem(bow.index(), spent);
        try {
            for (int i = 0; i < charges.size(); ++i) {
                var ammo = charges.get(i);
                int ordinal = charges.size() == 2 ? (i == 0 ? -1 : 1) : i == 0 ? 0 : i == 1 ? -1 : 1;
                double spread = Math.toRadians(ordinal * 10);
                var velocity = forward.clone().multiply(Math.cos(spread))
                        .add(right.clone().multiply(Math.sin(spread))).multiply(3.15);
                boolean recoverable = mode != GameMode.CREATIVE && !ammo.hasData(INTANGIBLE_PROJECTILE);
                int flags = (recoverable ? ProjectileView.PICKUP : ProjectileView.CREATIVE)
                        | (ammo.getType() == Material.SPECTRAL_ARROW ? ProjectileView.SPECTRAL : 0)
                        | ProjectileView.CROSSBOW | ProjectileView.CRITICAL | (pierce << ProjectileView.PIERCE_SHIFT);
                var candidate = ProjectileView.reserve(player, eye, velocity, wear.before(), 2, flags, 0);
                if (candidate == null) return false;
                reserved.add(candidate);
                var arrow = (AbstractArrow) candidate.handle();
                var event = new EntityShootBowEvent(player, wear.before().clone(), ammo.clone(), arrow, hand, 1f, true);
                if (plugins != null) plugins.call(event);
                if (event.isCancelled() || !PlayerArrows.ready(player, world, mode) ||
                        !inventory.matchesEquipment(bow)) return false;
                if (event.getProjectile() == arrow) {
                    if (arrow.isDead() || !PlayerArrows.launchAllowed(arrow)) return false;
                    volley.add(candidate);
                } else if (!(event.getProjectile() instanceof Projectile other) ||
                        !other.isValid() || other.getWorld() != world) return false;
                if (!PlayerArrows.ready(player, world, mode) || !inventory.matchesEquipment(bow)) return false;
                spent = PlayerProtection.preparedWear(player, wear, 1, false);
                if (!PlayerArrows.ready(player, world, mode) || !inventory.matchesEquipment(bow)) return false;
                if (spent == null) break;
                wear = new CombatItem(bow.index(), spent);
            }
            if (!inventory.commitBow(bow, null, false, spent, () -> publish(volley))) return false;
            if (spent == null) PlayerProtection.broken(player, wear);
            world.playSound(player.getLocation(), Sound.ITEM_CROSSBOW_SHOOT, SoundCategory.PLAYERS, 1f, 1f);
            return true;
        } finally {
            for (var ticket : reserved) ticket.close();
        }
    }
}
