package com.mcchajian.rt.inventory;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** The concurrent hand-off is independent of the native store and Paper listener tests. */
@SuppressWarnings("deprecation")
public final class MiningBreakTest {
    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }

    private static int cost(Material material, String path) {
        return BlockHarvest.damagePerBlock(new ItemStack(material), "minecraft:" + path, 0);
    }

    public static void main(String[] args) {
        check(BlockHarvestData.TOOLS.size() == 38, "registry count");
        for (var entry : BlockHarvestData.TOOLS.entrySet()) {
            String name = entry.getKey();
            int expected = name.endsWith("_sword") || name.equals("mace") || name.equals("trident") ? 2 : 1;
            check(entry.getValue().damagePerBlock == expected, name);
        }
        check(cost(Material.DIAMOND_PICKAXE, "stone") == 1 && cost(Material.TRIDENT, "stone") == 2 &&
                cost(Material.BOW, "stone") == 0 && cost(Material.IRON_SWORD, "short_grass") == 0 &&
                cost(Material.SHEARS, "short_grass") == 1 && cost(Material.SHEARS, "fire") == 0 &&
                cost(Material.SHEARS, "soul_fire") == 0, "hardness and shears");
        var inv = new PlayerInventoryImpl(null);
        var first = new ItemStack(Material.WOODEN_PICKAXE);
        first.setDurability((short) 57);
        inv.setItemInMainHand(first);
        int actor = 574;
        InventoryBridge.registerForPlayer(actor, inv);
        try {
            for (int x : new int[]{-1, 0}) InventoryBridge.captureBreakTool(actor, 1, x, 69, 7, 3);
            var hand = inv.captureMiningHand();
            var before = inv.currentMiningTool(hand);
            var after = before.before().clone();
            after.setDurability((short) 58);
            check(inv.commitMiningWear(hand, before, after), "first queued wear");
            check(!inv.commitMiningWear(hand, before, after), "stale event");
            var later = inv.currentMiningTool(hand);
            check(later.before().getDurability() == 58 && inv.commitMiningWear(hand, later, null),
                    "second pending action can consume the last point");
            check(inv.currentMiningTool(hand) == null, "broken");
            check(MiningBreak.claim(actor, 2, -1, 69, 7, 3, false) == null &&
                    MiningBreak.forDrop(actor + 1, 1, -1, 69, 7, 3) == null, "dimension and actor isolation");
            var event = MiningBreak.claim(actor, 1, -1, 69, 7, 3, false);
            check(event.original().getDurability() == 57 &&
                    MiningBreak.claim(actor, 1, -1, 69, 7, 3, false) == null &&
                    MiningBreak.forDrop(actor, 1, -1, 69, 7, 3) == event &&
                    MiningBreak.forDrop(actor, 1, -1, 69, 7, 3) == null, "one time loot");
            var early = MiningBreak.forDrop(actor, 1, 0, 69, 7, 3);
            check(early != null && MiningBreak.claim(actor, 1, 0, 69, 7, 3, false) == early, "slow tick");
            InventoryBridge.captureBreakTool(actor, 1, 1, 69, 7, 3);
            inv.setItemInMainHand(first.clone());
            check(MiningBreak.forDrop(actor, 1, 1, 69, 7, 3).original() == null, "empty hand is not a miss");
            var original = inv.captureMiningHand();
            inv.setItemInMainHand(first.clone());
            check(inv.currentMiningTool(original) == null, "identical replacement");
            for (int i = 0; i <= 4096; i++) InventoryBridge.captureBreakTool(actor, 2, i, 75, 12, 42);
            check(MiningBreak.claim(actor, 2, 0, 75, 12, 42, false) == null &&
                    MiningBreak.claim(actor, 2, 4096, 75, 12, 42, true) != null &&
                    MiningBreak.forDrop(actor, 2, 4096, 75, 12, 42) == null, "bounded queue and managed break");
        } finally {
            InventoryBridge.unregisterForPlayer(actor);
        }
        System.out.println("PASS mining costs, retained loot, overlapping breaks, replacement and queue bounds");
    }
}
