package com.mcchajian.rt.inventory;

import com.mcchajian.rt.bukkit.PlayerFieldItems;
import org.bukkit.Material;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Standalone checks for the network fast path and listener re-entry protection. */
public final class FieldToolTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        int count = 0;
        for (var material : Material.values()) {
            if (PlayerFieldItems.accepts(material)) count++;
        }
        check(count == 25, "expected 21 tools and 4 consumables, got " + count);
        check(PlayerFieldItems.accepts(Material.COPPER_AXE) && PlayerFieldItems.accepts(Material.NETHERITE_HOE)
                && PlayerFieldItems.accepts(Material.WOODEN_SHOVEL) && PlayerFieldItems.accepts(Material.BONE_MEAL)
                && !PlayerFieldItems.accepts(Material.DIAMOND_PICKAXE) && !PlayerFieldItems.accepts(Material.AIR)
                && !PlayerFieldItems.accepts(null), "classification");
        var inv = new PlayerInventoryImpl(null);
        var axe = new ItemStack(Material.IRON_AXE);
        inv.setItemInMainHand(axe);
        inv.setItemInOffHand(axe.clone());
        var main = inv.handSlot(EquipmentSlot.HAND);
        var off = inv.handSlot(EquipmentSlot.OFF_HAND);
        var sameMain = inv.watchHand(main);
        var sameOff = inv.watchHand(off);
        check(sameMain.getAsBoolean() && sameOff.getAsBoolean(), "both stable");
        inv.setItemInOffHand(inv.getItemInOffHand().clone());
        check(!sameOff.getAsBoolean() && sameMain.getAsBoolean(), "equal replacement in other slot");
        inv.getItemInMainHand().setAmount(0);
        check(!sameMain.getAsBoolean(), "aliased mutation");
        inv.clear();
        var empty = inv.watchHand(inv.handSlot(EquipmentSlot.OFF_HAND));
        check(empty.getAsBoolean(), "empty hand");
        inv.setHeldItemSlot(1);
        check(!empty.getAsBoolean(), "selected slot changed");
        System.out.println("PASS FieldToolTest");
    }
}
