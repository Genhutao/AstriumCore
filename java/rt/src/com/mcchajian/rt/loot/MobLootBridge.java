package com.mcchajian.rt.loot;

import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.command.LootTables;
import com.mcchajian.rt.inventory.ItemRegistryIds;

/**
 * 实体击杀掉落桥（第 31 轮）：native 生物子系统在玩家击杀结算时经 JNI upcall 调用
 * {@link #evaluateEntityLoot(String, int)}，让模组实体掉落按真实实体战利品表
 * （{@code data/<ns>/loot_table/entities/<path>.json}，数据包 + 模组 jar）求值。
 *
 * <p>返回 {@code null} = 无该实体表或表含不支持条件/函数 → native 回退内置掉落表
 * （原版生物）或不掉落（模组生物），绝不编造物品；空数组 = 表真实求值为无掉落。
 */
public final class MobLootBridge {

    private MobLootBridge() {
    }

    /**
     * @param entityTypeId 实体类型 id（如 {@code graveyard:ghoul} / {@code zombie}）
     * @param looting      抢夺等级（当前近战路径恒为 0）
     * @return 交替的 {@code {itemId, count, ...}}；{@code null} = 无表/不支持
     */
    public static int[] evaluateEntityLoot(final String entityTypeId, final int looting,
            final int flags) {
        try {
            final java.util.List<ItemStack> stacks = LootTables.evaluateEntity(entityTypeId,
                    true, looting, (flags & 1) != 0, (flags & 2) != 0);
            if (stacks == null) {
                System.out.println("[loot] entity " + entityTypeId + " -> null (no table)");
                return null;
            }
            if (stacks.isEmpty()) {
                System.out.println("[loot] entity " + entityTypeId + " -> empty (table evaluated to no drops)");
            }
            final int[] out = new int[stacks.size() * 2];
            int n = 0;
            for (final ItemStack stack : stacks) {
                if (stack == null || stack.isEmpty() || stack.getAmount() <= 0) {
                    continue;
                }
                final int itemId = stack.isModItem()
                        ? stack.getModItemRuntimeId()
                        : ItemRegistryIds.idOf(stack.getType());
                if (itemId <= 0) {
                    continue;
                }
                out[n++] = itemId;
                out[n++] = stack.getAmount();
            }
            return java.util.Arrays.copyOf(out, n);
        } catch (final RuntimeException | LinkageError ex) {
            System.out.println("[loot] entity table fallback for " + entityTypeId + ": "
                    + ex.getMessage());
            return null;
        }
    }
}
