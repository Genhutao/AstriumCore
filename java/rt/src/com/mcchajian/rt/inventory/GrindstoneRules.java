package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.RepairResult.decode;
import static com.mcchajian.rt.inventory.RepairResult.none;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

/** Grindstone previews are pure. XP is rolled once by the host after the full result is taken. */
final class GrindstoneRules {
    private GrindstoneRules() {}

    private static int xp(Map<Enchantment, Integer> levels) {
        int sum = 0;
        for (var entry : levels.entrySet()) {
            if (entry.getKey().isCursed()) continue;
            final int id = entry.getKey().networkId();
            sum += EnchantingData.MIN_BASE[id] + EnchantingData.MIN_PER[id] * (entry.getValue() - 1);
        }
        return sum;
    }

    private static int remaining(int max, ItemMetaImpl meta) {
        return max - Math.min(max, Math.max(0, meta.getDamage()));
    }

    static byte[] evaluate(int leftId, byte[] leftPayload, int rightId, byte[] rightPayload, int rightCount) {
        if (leftId <= 0 && rightId <= 0 || rightId > 0 && rightCount != 1) return none();
        final ItemStack left = decode(leftId, leftPayload, 1);
        final ItemStack right = decode(rightId, rightPayload, rightCount);
        if (leftId > 0 && left == null || rightId > 0 && right == null) return none();
        final ItemStack first = left == null ? right : left;
        if (first == null || first.isEmpty()) return none();
        final boolean pair = left != null && right != null;
        final ItemStack result = first.clone();
        final ItemMetaImpl meta = (ItemMetaImpl) first.getItemMeta();
        final Map<Enchantment, Integer> levels = new LinkedHashMap<>(EnchantmentRules.crafting(meta));
        int reward = xp(levels);
        if (!pair && levels.isEmpty()) return none();
        if (pair) {
            if (left.getType() != right.getType()) return none();
            final ItemMetaImpl other = (ItemMetaImpl) right.getItemMeta();
            final int max = ItemComponentDefaults.maxDamage(left.getType());
            if (max > 0 && !meta.isUnbreakable()) {
                final int damage = Math.max(0, max - remaining(max, meta) - remaining(max, other) - max * 5 / 100);
                if (damage == 0) meta.resetDamage();
                else meta.setDamage(damage);
            } else {
                if (levels.isEmpty() || left.getMaxStackSize() < 2 || !left.isSimilar(right)) return none();
                result.setAmount(2);
            }
            final var incoming = EnchantmentRules.crafting(other);
            reward += xp(incoming);
            incoming.forEach((key, level) -> {
                if (key.isCursed()) levels.putIfAbsent(key, level);
            });
        }
        levels.keySet().removeIf(key -> !key.isCursed());
        EnchantmentRules.replace(meta, levels);
        if (result.getType() == Material.ENCHANTED_BOOK && levels.isEmpty()) result.setType(Material.BOOK);
        int penalty = 0;
        for (int i = 0; i < levels.size(); ++i) penalty = RepairResult.increasedCost(penalty);
        meta.repairCost = penalty == 0 ? null : penalty;
        if (!result.setItemMeta(meta)) return none();
        final int id = ItemRegistryIds.idOf(result.getType());
        if (id <= 0) return none();
        return RepairResult.pack(id, reward, right == null ? 0 : 1,
                result.getAmount() == 2 ? RepairResult.TWO_ITEMS : 0,
                ContainerStackCodec.encodeDiskStack(result));
    }
}
