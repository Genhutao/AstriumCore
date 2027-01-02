package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.command.LootTables;
import com.mcchajian.rt.command.builtin.SoundRegistryIds;
import com.mcchajian.rt.entity.CombatMob;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;

/** The host resolves a lethal hit after listeners, then publishes this snapshot once. */
final class MobDeath {
    private final int dimension;
    private final Location position;
    private final List<ItemStack> items = new ArrayList<>();
    private final byte[] result;
    private final int directReward;
    private final boolean witherReward;
    private final LivingEntity roseSource;
    private final McPlayer killer;
    private final TrialEffects.Result trial;

    MobDeath(EntityDamageEvent hit, int dimension, int lootContext, boolean loot,
             boolean hostile, boolean xpCapacity, int[] fallback) {
        this.dimension = dimension;
        this.killer = hit.getDamageSource().getCausingEntity() instanceof McPlayer player ? player : null;
        LivingEntity entity = (LivingEntity) hit.getEntity();
        this.position = entity.getLocation().clone();
        if (entity instanceof org.bukkit.entity.Ageable age && !age.isAdult()) loot = false;
        boolean onFire = loot && (hit.getDamageSource().getDamageType() == org.bukkit.damage.DamageType.ON_FIRE ||
                entity.getFireTicks() > 0);
        var drops = loot ? rolls(entity, killer != null, lootContext, onFire, fallback)
                : new ArrayList<ItemStack>();
        witherReward = loot && entity.getType() == org.bukkit.entity.EntityType.WITHER;
        if (witherReward &&
                drops.stream().noneMatch(stack -> stack.getType() == Material.NETHER_STAR)) {
            drops.add(new ItemStack(Material.NETHER_STAR));
        }
        if (loot && killer != null && entity.getType() == org.bukkit.entity.EntityType.GHAST &&
                hit.getDamageSource().getDamageType() == org.bukkit.damage.DamageType.FIREBALL &&
                hit.getDamageSource().getDirectEntity() instanceof org.bukkit.entity.LargeFireball &&
                drops.stream().noneMatch(stack -> stack.getType() == Material.MUSIC_DISC_TEARS)) {
            // Insert before the event so plugins can still veto, remove or replace the rare drop.
            drops.add(new ItemStack(Material.MUSIC_DISC_TEARS));
        }
        var event = new EntityDeathEvent(entity, hit.getDamageSource(), drops,
                loot && (killer != null || entity.getType() == org.bukkit.entity.EntityType.ENDER_DRAGON)
                        ? reward(entity, hostile) : 0);
        event.setReviveHealth(entity.getMaxHealth());
        event.setDeathSound(DeathSound.forEntity(entity.getType().name()));
        event.setDeathSoundCategory(hostile ? SoundCategory.HOSTILE : SoundCategory.NEUTRAL);
        CombatMob.deathCallback(hit, true);
        try {
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(event);
        } finally {
            CombatMob.deathCallback(hit, false);
        }
        double revive = 0;
        int experience = 0, sound = -1, category = 0;
        float volume = event.getDeathSoundVolume(), pitch = event.getDeathSoundPitch();
        if (event.isCancelled()) {
            revive = event.getReviveHealth();
            if (!Double.isFinite(revive) || revive <= 0 || revive > entity.getMaxHealth()) {
                revive = entity.getMaxHealth();
            }
        } else {
            experience = Math.max(0, event.getDroppedExp());
            for (var stack : event.getDrops()) {
                if (stack != null && !stack.isEmpty() && stack.getAmount() > 0) items.add(stack.clone());
            }
            if (event.shouldPlayDeathSound() && Float.isFinite(volume) && volume > 0 && Float.isFinite(pitch)) {
                try {
                    if (event.getDeathSound() != null) {
                        Integer id = SoundRegistryIds.id(event.getDeathSound().getKey().toString());
                        if (id != null) sound = id;
                        var source = event.getDeathSoundCategory();
                        category = source == null ? SoundCategory.NEUTRAL.ordinal() : source.ordinal();
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    sound = -1;
                }
            }
        }
        roseSource = !event.isCancelled() && hit.getDamageSource().getCausingEntity() instanceof org.bukkit.entity.Wither
                ? entity : null;
        trial = event.isCancelled() ? null : TrialEffects.capture(entity, position);
        directReward = xpCapacity ? 0 : experience;
        result = ByteBuffer.allocate(25).putDouble(revive).putInt(xpCapacity ? experience : 0).putInt(sound)
                .put((byte) category).putFloat(volume).putFloat(pitch).array();
    }

    byte[] resolution() { return result; }

    void publish() {
        var spawned = new ArrayList<Item>(items.size());
        try {
            for (var stack : items) {
                if (witherReward && !stack.isModItem() && stack.getType() == Material.NETHER_STAR &&
                        position.getWorld() instanceof McWorld world) {
                    spawned.add(com.mcchajian.rt.entity.McItem.spawnWitherReward(
                            stack, McWorld.spreadLocation(position), world, dimension));
                } else {
                    spawned.add(McWorld.dropForDimension(position.getWorld(), position, stack, dimension));
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            for (var item : spawned) {
                try {
                    item.remove();
                } catch (RuntimeException | LinkageError rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            System.err.println("[mobs] death drops rejected: " + failure);
        }
        if (directReward > 0 && killer != null) {
            // Exhausted orb capacity must not make the target invulnerable or
            // erase the earned XP. This path creates no synthetic pickup event.
            var change = new org.bukkit.event.player.PlayerExpChangeEvent(killer, directReward);
            var plugins = BukkitBridge.pluginManager();
            if (plugins != null) plugins.call(change);
            killer.giveExp(change.getAmount(), true);
        }
        TrialEffects.publish(trial);
        if (roseSource != null) WitherRoses.publish(roseSource, position);
    }

    private static List<ItemStack> rolls(LivingEntity entity, boolean playerKill, int context, boolean onFire, int[] fallback) {
        String name = entity.getName();
        try {
            var rolled = LootTables.evaluateEntity(name, playerKill, context & 255, onFire, (context & 256) != 0);
            if (rolled != null) return new ArrayList<>(rolled);
        } catch (RuntimeException | LinkageError failure) {
            System.err.println("[mobs] loot table fallback for " + name + ": " + failure);
        }
        if (entity.getType() == org.bukkit.entity.EntityType.WITHER_SKELETON)
            return WitherSkeletonRules.fallback(playerKill, context & 255);
        if (entity.getType() == org.bukkit.entity.EntityType.SHULKER) {
            var shells = new ArrayList<ItemStack>();
            int chance = 8 + (playerKill ? Math.min(context & 255, 8) : 0);
            if (java.util.concurrent.ThreadLocalRandom.current().nextInt(16) < chance)
                shells.add(new ItemStack(Material.SHULKER_SHELL));
            return shells;
        }
        var result = new ArrayList<ItemStack>();
        if (fallback == null) return result;
        for (int i = 0; i + 2 < fallback.length; i += 3) {
            Material type = Material.matchMaterial(ItemRegistryIds.nameOf(fallback[i]));
            if (type == null || type == Material.AIR) continue;
            int size = ThreadLocalRandom.current().nextInt(fallback[i + 1], fallback[i + 2] + 1);
            if (size > 0) result.add(new ItemStack(type, size));
        }
        return result;
    }

    // Base rewards in the 1.21.11 entity classes. No simulated mob equipment
    // or baby status is available, so only the unarmored adult base applies.
    private static int reward(LivingEntity entity, boolean hostile) {
        return switch (entity.getType().name()) {
            case "UNKNOWN", "BAT", "IRON_GOLEM", "SNOW_GOLEM", "VILLAGER", "WANDERING_TRADER" -> 0;
            case "ENDER_DRAGON" -> {
                var fight = ((org.bukkit.entity.EnderDragon)entity).getDragonBattle();
                yield fight != null && !fight.hasBeenPreviouslyKilled() ? 12000 : 500;
            }
            case "WITHER" -> 50;
            case "RAVAGER", "PIGLIN_BRUTE" -> 20;
            case "BLAZE", "BREEZE", "EVOKER", "GUARDIAN", "ELDER_GUARDIAN" -> 10;
            case "HOGLIN", "ZOGLIN", "SHULKER", "WARDEN" -> 5;
            case "SLIME", "MAGMA_CUBE" -> 1;
            case "PIG", "COW", "SHEEP", "CHICKEN", "MOOSHROOM", "RABBIT", "WOLF", "CAT",
                 "MULE", "DONKEY", "HORSE", "PARROT", "LLAMA", "TRADER_LLAMA", "OCELOT", "FOX",
                 "PANDA", "POLAR_BEAR", "BEE", "CAMEL", "GOAT", "TURTLE", "ARMADILLO", "SNIFFER",
                 "AXOLOTL", "STRIDER", "COD", "TROPICAL_FISH", "SALMON", "PUFFERFISH", "SQUID",
                 "GLOW_SQUID", "DOLPHIN", "FROG", "TADPOLE", "NAUTILUS" -> ThreadLocalRandom.current().nextInt(1, 4);
            default -> hostile ? 5 : 0;
        };
    }
}
