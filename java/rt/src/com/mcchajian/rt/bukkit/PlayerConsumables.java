package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.inventory.InventoryBridge;
import com.mcchajian.rt.inventory.ItemComponentDefaults;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.CombatItem;
import com.mcchajian.rt.player.PlayerDamage;
import io.papermc.paper.datacomponent.item.FoodProperties;
import java.util.ArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.damage.DamageType;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Finish a timed use without holding inventory locks across events, world access or network I/O. */
final class PlayerConsumables {
    private PlayerConsumables() {}

    private static FoodProperties food(Material type) {
        int index = ItemComponentDefaults.indexOf(type);
        return index >= 0 && ItemComponentDefaults.has(index, 23)
                && ItemComponentDefaults.value(index, 23) instanceof FoodProperties props ? props : null;
    }

    private static boolean drink(Material type) {
        return type == Material.POTION || type == Material.MILK_BUCKET ||
                type == Material.OMINOUS_BOTTLE || type == Material.HONEY_BOTTLE;
    }

    static int duration(McPlayer p, ItemStack held) {
        Material type = held.getType();
        if (drink(type)) return type == Material.HONEY_BOTTLE ? 40 : 32;
        FoodProperties props = food(type);
        if (props == null) return 0;
        if (p.getGameMode() != GameMode.CREATIVE && p.getFoodLevel() >= 20 && !props.canAlwaysEat()) return -1;
        return type == Material.DRIED_KELP ? 16 : 32;
    }

    private static ItemStack container(Material type) {
        return switch (type) {
            case HONEY_BOTTLE, POTION -> new ItemStack(Material.GLASS_BOTTLE);
            case MILK_BUCKET -> new ItemStack(Material.BUCKET);
            case MUSHROOM_STEW, SUSPICIOUS_STEW, RABBIT_STEW, BEETROOT_SOUP -> new ItemStack(Material.BOWL);
            default -> null;
        };
    }

    private static boolean unsupported(ItemStack stack) {
        return stack != null && (stack.isModItem() || (!stack.getType().isAir() &&
                (stack.getAmount() <= 0 || stack.getAmount() > stack.getMaxStackSize())));
    }

    /** Result bits 7 and 8 are sent to survival_tick. Zero means a refused use. */
    static int complete(McPlayer p, CombatItem held, EquipmentSlot hand, BooleanSupplier current) {
        var event = new PlayerItemConsumeEvent(p, held.before().clone(), hand);
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) plugins.call(event);
        if (event.isCancelled() || !current.getAsBoolean()) return 0;
        final ItemStack used = event.getItem();
        final ItemStack replacement = event.getReplacement();
        if (unsupported(used) || unsupported(replacement)) return 0;
        final Material type = used.getType();
        final FoodProperties props = type.isAir() ? null : food(type);
        final boolean consume = (props != null || drink(type)) && p.getGameMode() != GameMode.CREATIVE;
        ItemStack result = used;
        ItemStack extra = null;
        if (consume) {
            if (used.getAmount() == 1) result = container(type);
            else {
                result = used.clone();
                result.setAmount(used.getAmount() - 1);
                extra = container(type);
            }
        }
        if (replacement != null) result = replacement;
        var inventory = PlayerProtection.inventory(p);
        int committed = inventory.finishConsumption(held, result, extra);
        if (committed < 0) {
            var drop = McWorld.dropForPlayer(p.getWorld(), p.getLocation(), extra, p);
            if (drop == null) return 0;
            try {
                committed = current.getAsBoolean() ? inventory.finishConsumption(held, result, null) : 0;
            } finally {
                if (committed != 1) drop.remove();
            }
        }
        if (committed != 1) return 0;
        if (extra != null) p.updateInventory();
        // A FoodLevelChangeEvent veto affects nutrition only. The item transaction
        // above has already completed, including any explicit plugin replacement.
        if (props != null) {
            final var eaten = used.clone();
            eaten.setAmount(1);
            p.eatFood(props.nutrition(), props.saturation(), eaten);
        }
        try {
            effects(p, used);
        } catch (RuntimeException failure) {
            System.err.println("[play] consumed " + type + " but effect failed for " + p.getName() + ": " + failure);
        }
        return drink(type) ? 0x100 : 0x80;
    }

    private static void effects(McPlayer p, ItemStack used) {
        switch (used.getType()) {
            case POTION -> {
                for (var effect : InventoryBridge.potionEffects(used)) PotionImpacts.drink(p, effect);
            }
            case SUSPICIOUS_STEW -> {
                if (used.getItemMeta() instanceof org.bukkit.inventory.meta.SuspiciousStewMeta stew) {
                    for (var effect : stew.getCustomEffects()) apply(p, effect);
                }
            }
            case MILK_BUCKET -> {
                for (var effect : new ArrayList<PotionEffect>(p.getActivePotionEffects())) p.removePotionEffect(effect.getType());
            }
            case HONEY_BOTTLE -> p.removePotionEffect(PotionEffectType.POISON);
            case GOLDEN_APPLE, ENCHANTED_GOLDEN_APPLE -> {
                boolean enchanted = used.getType() == Material.ENCHANTED_GOLDEN_APPLE;
                apply(p, new PotionEffect(PotionEffectType.REGENERATION, enchanted ? 400 : 100, 1));
                if (enchanted) {
                    apply(p, new PotionEffect(PotionEffectType.RESISTANCE, 6000, 0));
                    apply(p, new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 6000, 0));
                }
                apply(p, new PotionEffect(PotionEffectType.ABSORPTION, 2400, enchanted ? 3 : 0));
            }
            case PUFFERFISH -> {
                apply(p, new PotionEffect(PotionEffectType.POISON, 1200, 1));
                apply(p, new PotionEffect(PotionEffectType.HUNGER, 300, 2));
                apply(p, new PotionEffect(PotionEffectType.NAUSEA, 300, 0));
            }
            case CHICKEN, ROTTEN_FLESH -> {
                float chance = used.getType() == Material.CHICKEN ? 0.3f : 0.8f;
                if (ThreadLocalRandom.current().nextFloat() < chance)
                    apply(p, new PotionEffect(PotionEffectType.HUNGER, 600, 0));
            }
            case SPIDER_EYE, POISONOUS_POTATO -> {
                if (used.getType() == Material.SPIDER_EYE || ThreadLocalRandom.current().nextFloat() < 0.6f)
                    apply(p, new PotionEffect(PotionEffectType.POISON, 100, 0));
            }
            case CHORUS_FRUIT -> {
                p.setCooldown(Material.CHORUS_FRUIT, 20);
                teleport(p);
            }
            case OMINOUS_BOTTLE -> apply(p, new PotionEffect(PotionEffectType.BAD_OMEN, 120000, 0));
            default -> { }
        }
    }

    private static void apply(McPlayer p, PotionEffect effect) {
        var type = effect.getType();
        int amp = Math.clamp(effect.getAmplifier(), 0, 20);
        if (type == PotionEffectType.INSTANT_HEALTH) p.heal(4.0 * (1 << amp), RegainReason.MAGIC);
        else if (type == PotionEffectType.INSTANT_DAMAGE)
            PlayerDamage.command(p, DamageType.MAGIC, 6.0 * (1 << amp), false);
        else {
            var current = p.getPotionEffect(type);
            if (current != null && (current.getAmplifier() > amp || (current.getAmplifier() == amp &&
                    (current.getDuration() < 0 || current.getDuration() > effect.getDuration())))) return;
            p.addPotionEffect(effect, true);
        }
    }

    private static void teleport(McPlayer p) {
        var from = p.getLocation();
        if (!(from.getWorld() instanceof McWorld world)) return;
        var random = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 16; ++attempt) {
            int x = from.getBlockX() + random.nextInt(-8, 8);
            int z = from.getBlockZ() + random.nextInt(-8, 8);
            int y = from.getBlockY() + random.nextInt(-8, 8);
            if (Math.abs(x) >= 30000000 || Math.abs(z) >= 30000000 || (x == from.getBlockX() && z == from.getBlockZ())) continue;
            // Only use the loaded dimension and a bounded vertical search.
            for (int depth = 0; depth < 16; ++depth) {
                var target = PlayerRespawnPoints.stand(from, world.dimensionId(), x, y - depth, z);
                if (target != null) {
                    p.teleport(target, TeleportCause.CONSUMABLE_EFFECT);
                    return;
                }
            }
        }
    }
}
