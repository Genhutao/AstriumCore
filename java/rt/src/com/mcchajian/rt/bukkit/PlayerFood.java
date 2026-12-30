package com.mcchajian.rt.bukkit;

import org.bukkit.GameMode;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.inventory.ItemStack;

/**
 * One food timer per player, shared by fast/slow regeneration and starvation.
 * Mutations and listener callbacks run on the host tick. This class never holds
 * an inventory or network lock while calling a plugin.
 */
final class PlayerFood {
    int saturatedRate = 10;
    int unsaturatedRate = 80;
    int starvationRate = 80;
    volatile int timer;
    boolean lastSprint;
    private int peacefulTicks;
    private boolean inHeal;
    private boolean inExhaustion;

    void reset(McPlayer p) {
        p.setFoodLevel(20);
        p.setSaturation(5f);
        p.setExhaustion(0f);
        timer = peacefulTicks = 0;
        p.movement.reset();
        lastSprint = false;
    }

    void exhaust(McPlayer p, float amount, ExhaustionReason why) {
        if (inExhaustion || amount <= 0f || !Float.isFinite(amount) ||
                p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) return;
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null) {
            final var event = new EntityExhaustionEvent(p, why, amount);
            inExhaustion = true;
            try {
                plugins.call(event);
            } finally {
                inExhaustion = false;
            }
            if (event.isCancelled()) return;
            amount = event.getExhaustion();
        }
        if (Float.isFinite(amount)) p.setExhaustion(p.getExhaustion() + amount);
    }

    void heal(McPlayer p, double amount, RegainReason why, boolean fast) {
        if (inHeal || !(amount > 0) || !Double.isFinite(amount) || p.getHealth() <= 0) return;
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null) {
            final var event = new EntityRegainHealthEvent(p, amount, why, fast);
            inHeal = true;
            try {
                plugins.call(event);
            } finally {
                inHeal = false;
            }
            if (event.isCancelled()) return;
            amount = event.getAmount();
        }
        final double current = p.getHealth();
        if (current > 0 && amount > 0 && Double.isFinite(amount)) {
            p.setHealth(Math.min(p.getMaxHealth(), current + amount));
        }
    }

    void changeFood(McPlayer p, int next, float saturation, ItemStack item) {
        final var plugins = BukkitBridge.pluginManager();
        if (plugins != null) {
            final var event = new FoodLevelChangeEvent(p, next, item);
            plugins.call(event);
            if (event.isCancelled()) return;
            next = event.getFoodLevel();
        }
        p.setFoodLevel(next);
        p.setSaturation(Math.min(p.getFoodLevel(), p.getSaturation() + saturation));
    }

    /** The low two result bits carry the live game mode. Bit 2 requests native starvation damage. */
    // Unlike eating an item, the saturation effect computes saturation from
    // the nutrition actually granted by FoodLevelChangeEvent.
    void saturate(McPlayer p, int amount) {
        int before = p.getFoodLevel();
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null) {
            var event = new FoodLevelChangeEvent(p, before + amount);
            plugins.call(event);
            if (event.isCancelled()) return;
            amount = event.getFoodLevel() - before;
        }
        p.setFoodLevel((int) Math.clamp((long) p.getFoodLevel() + amount, 0L, 20L));
        p.setSaturation(Math.min(p.getFoodLevel(), p.getSaturation() + 2f * amount));
    }

    int tick(McPlayer p, int difficulty, int flags, float distance, double health) {
        final boolean sprint = (flags & 1) != 0;
        if (sprint != lastSprint) {
            p.movement.observeSprint(sprint);
            lastSprint = sprint;
        }
        final int mode = p.getGameMode().getValue();
        if (!(health > 0) || mode == 1 || mode == 3) {
            timer = peacefulTicks = 0;
            return mode;
        }
        if (p.isFlying()) {
            flags &= ~(2 | 4);
            distance = 0;
        }
        final int foodBefore = p.getFoodLevel();
        final boolean natural = McWorld.naturalRegeneration();
        // The host already supplied current health. An idle player with no
        // pending metabolism needs no extra pool reads or event dispatch.
        if (difficulty != 0 && foodBefore > 0 && (flags & 4) == 0
                && (distance <= 0 || ((flags & 2) == 0 && !p.isSprinting()))
                && p.getExhaustion() <= 4f
                && (!natural || foodBefore < 18 || health >= p.getMaxHealth())) {
            timer = peacefulTicks = 0;
            return mode;
        }
        final float saturationBefore = p.getSaturation();
        boolean starve = false;
        if ((flags & 4) != 0) {
            if (p.isSprinting()) exhaust(p, 0.2f, ExhaustionReason.JUMP_SPRINT);
            else exhaust(p, 0.05f, ExhaustionReason.JUMP);
        }
        if (distance > 0) {
            if ((flags & 2) != 0) exhaust(p, 0.01f * distance, ExhaustionReason.SWIM);
            else if (p.isSprinting()) exhaust(p, 0.1f * distance, ExhaustionReason.SPRINT);
        }
        if (p.getExhaustion() > 4f) {
            p.setExhaustion(p.getExhaustion() - 4f);
            if (p.getSaturation() > 0f) p.setSaturation(Math.max(0f, p.getSaturation() - 1f));
            else if (difficulty != 0) changeFood(p, Math.max(0, p.getFoodLevel() - 1), 0f, null);
        }
        if (difficulty == 0 && natural) {
            if (++peacefulTicks == 20) {
                if (p.getHealth() < p.getMaxHealth()) heal(p, 1, RegainReason.REGEN, false);
                peacefulTicks = 0;
            }
            if (peacefulTicks % 10 == 0 && p.getFoodLevel() < 20) {
                changeFood(p, p.getFoodLevel() + 1, 0f, null);
            }
        } else peacefulTicks = 0;
        final int level = p.getFoodLevel();
        if (natural && level >= 18 && p.getHealth() < p.getMaxHealth()) {
            final boolean fast = level == 20 && p.getSaturation() > 0;
            if (++timer >= (fast ? saturatedRate : unsaturatedRate)) {
                timer = 0;
                final float cost = fast ? Math.min(p.getSaturation(), 6f) : 6f;
                heal(p, cost / 6f, RegainReason.SATIATED, fast);
                exhaust(p, cost, ExhaustionReason.REGEN);
            }
        } else if (level == 0 && difficulty != 0) {
            if (++timer >= starvationRate) {
                timer = 0;
                final double floor = difficulty == 3 ? 0 : (difficulty == 2 ? 1 : 10);
                starve = p.getHealth() > floor;
            }
        } else timer = 0;
        if (foodBefore != p.getFoodLevel() || saturationBefore != p.getSaturation()
                || health != p.getHealth()) p.sendHealthUpdate();
        return p.getGameMode().getValue() | (starve ? 4 : 0);
    }
}
