package com.mcchajian.rt.bukkit;

import com.destroystokyo.paper.event.entity.CreeperIgniteEvent;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import java.lang.reflect.Proxy;
import org.bukkit.Material;
import org.bukkit.entity.Creeper;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.entity.CreeperPowerEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;

public final class CreeperTest {
    private static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }

    private static void invalid(int value, int min, int max) {
        try {
            CreeperActions.checked(value, min, max);
            throw new AssertionError("Accepted " + value);
        } catch (IllegalArgumentException expected) { }
    }

    private static void payment() {
        var inventory = new PlayerInventoryImpl(null);
        inventory.setItemInOffHand(new ItemStack(Material.FIRE_CHARGE, 2));
        var original = inventory.handSlot(EquipmentSlot.OFF_HAND);
        var same = inventory.watchHand(original);
        var replacement = original.proposal();
        replacement.setAmount(1);
        int[] commits = {0};
        check(inventory.commitBucket(original, replacement, null, () -> {
            ++commits[0];
            return false;
        }) == 0 && inventory.getItemInOffHand().getAmount() == 2, "stale world must not charge");
        inventory.setItemInOffHand(original.proposal());
        check(inventory.commitBucket(original, replacement, null, () -> same.getAsBoolean() &&
                ++commits[0] > 0) == 0 && commits[0] == 1, "equal replacement must not ignite");
        var fresh = inventory.handSlot(EquipmentSlot.OFF_HAND);
        check(inventory.commitBucket(fresh, replacement, null, () -> ++commits[0] > 0) == 1 &&
                inventory.getItemInOffHand().getAmount() == 1, "exactly one payment");
        check(inventory.commitBucket(fresh, replacement, null, () -> ++commits[0] > 0) == 0 &&
                commits[0] == 2, "duplicate charge");
    }

    public static void main(String[] args) {
        payment();
        int[] original = {0, 30, 0, 3, 0, 0, -1, 1};
        var state = CreeperActions.State.parse(original);
        check(state != null && !state.ignited() && !state.powered() && state.radius() == 3 &&
                state.maxFuse() == 30 && state.swell() == -1, "default");
        int[] extreme = {1, 32767, 32767, 32, 1, Integer.MAX_VALUE, 1, Integer.MAX_VALUE};
        var last = CreeperActions.State.parse(extreme);
        check(last != null && last.powered() && last.ignited() && last.igniter() == Integer.MAX_VALUE,
                "charged and bounded");
        int[] invalid = {2, 0, 31, 33, -1, -1, -2, 0};
        check(CreeperActions.State.parse(null) == null && CreeperActions.State.parse(new int[7]) == null,
                "bounds");
        for (int i = 0; i < invalid.length; i++) {
            int[] row = original.clone();
            row[i] = invalid[i];
            check(CreeperActions.State.parse(row) == null, "bad field " + i);
        }
        invalid(0, 1, 32767);
        invalid(31, 0, 30);
        invalid(-1, 0, 32);
        var creeper = (Creeper) Proxy.newProxyInstance(Creeper.class.getClassLoader(),
                new Class<?>[]{Creeper.class}, (proxy, method, a) -> null);
        var light = new CreeperIgniteEvent(creeper, true);
        var power = new CreeperPowerEvent(creeper, CreeperPowerEvent.PowerCause.SET_ON);
        var click = new PlayerInteractEntityEvent(null, creeper, EquipmentSlot.OFF_HAND);
        check(light.isIgnited() && light.getEntity() == creeper && !light.isCancelled() &&
                light.getHandlers() == CreeperIgniteEvent.getHandlerList(), "ignite");
        check(power.getEntity() == creeper && power.getCause() == CreeperPowerEvent.PowerCause.SET_ON &&
                power.getLightning() == null && power.getHandlers() == CreeperPowerEvent.getHandlerList(), "power");
        check(click.getRightClicked() == creeper && click.getHand() == EquipmentSlot.OFF_HAND &&
                click.getHandlers() == PlayerInteractEntityEvent.getHandlerList(), "hand");
        light.setIgnited(false);
        click.setCancelled(true);
        check(!light.isIgnited() && click.isCancelled() && !power.isCancelled(), "independent vetoes");
        System.out.println("PASS creeper snapshots, fuse bounds, ignition and power events");
    }
}
