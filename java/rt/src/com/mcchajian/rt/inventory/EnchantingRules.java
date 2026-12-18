package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import io.papermc.paper.datacomponent.item.Enchantable;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerRegistry;

/**
 * 附魔台真实规则（1.21.11）：报价生成（{@code EnchantmentHelper.getEnchantmentCost} /
 * {@code selectEnchantment}）与点击应用（{@code EnchantmentMenu.clickMenuButton}）。
 *
 * <p>数据全部来自 {@link EnchantingData}（真实注册表导出）：43 附魔的线缆 id、权重、等级/成本
 * 线性参数、可附魔物品、冲突集；物品可附魔值来自真实 {@code enchantable} 组件。随机数用
 * {@link java.util.Random}（与 vanilla LegacyRandomSource 同算法），以服务端 seed 复现报价与
 * 实际附魔列表（与 {@code getEnchantmentList} 的 seed+i 规则一致）。
 */
final class EnchantingRules {

    private static final Map<String, Integer> ENCHANTABILITY = buildEnchantability();

    /** 物品名（小写、无命名空间）→ 可附魔值；无 enchantable 组件返回 0。 */
    private static int enchantability(final ItemStack stack) {
        if (stack == null || stack.getType() == null) {
            return 0;
        }
        final String key = stack.getType().name().toLowerCase(Locale.ROOT);
        final Integer v = ENCHANTABILITY.get(key);
        if (v != null) {
            return v.intValue();
        }
        // 兜底：从真实 item 组件表读取 enchantable（31 = DataComponentTypes.ENCHANTABLE）。
        final int index = ItemComponentDefaults.indexOf(stack.getType());
        if (index >= 0) {
            try {
                final Object value = ItemComponentDefaults.value(index, 31);
                if (value instanceof Enchantable e) {
                    return e.value();
                }
            } catch (final RuntimeException | LinkageError ignored) {
                // fall through
            }
        }
        return 0;
    }

    private static Map<String, Integer> buildEnchantability() {
        final Map<String, Integer> out = new HashMap<>();
        for (int i = 0; i < EnchantingData.ENCHANTABLE_NAMES.length; i++) {
            out.put(EnchantingData.ENCHANTABLE_NAMES[i], Integer.valueOf(EnchantingData.ENCHANTABLE_VALUES[i]));
        }
        return out;
    }

    private static ItemStack decode(final int itemId, final byte[] payload) {
        final String name = ItemRegistryIds.nameOf(itemId);
        if (name == null || name.isEmpty()) {
            return null;
        }
        try {
            return ContainerStackCodec.decodeDiskStack(name.toLowerCase(Locale.ROOT), 1,
                    payload == null ? new byte[0] : payload);
        } catch (final RuntimeException invalid) {
            return null;
        }
    }

    private static boolean compatible(final int a, final int b) {
        if (a == b) {
            return true;
        }
        return !commaContains(EnchantingData.CONFLICTS[a], EnchantingData.KEYS[b])
                && !commaContains(EnchantingData.CONFLICTS[b], EnchantingData.KEYS[a]);
    }

    private static boolean commaContains(final String row, final String value) {
        if (row == null || row.isEmpty()) {
            return false;
        }
        int start = 0;
        while (start <= row.length()) {
            final int comma = row.indexOf(',', start);
            final int end = comma < 0 ? row.length() : comma;
            if (end - start == value.length() && row.regionMatches(start, value, 0, value.length())) {
                return true;
            }
            if (comma < 0) {
                break;
            }
            start = comma + 1;
        }
        return false;
    }

    private static boolean primaryContains(final int enchant, final String itemName) {
        return commaContains(EnchantingData.PRIMARY[enchant], itemName);
    }

    /** 候选 [wireId, level, weight]（按 IN_TABLE_ORDER 顺序，供加权随机保持 vanilla 顺序）。 */
    private static List<int[]> available(final int level, final ItemStack stack, final boolean book) {
        final String itemName = stack.getType().name().toLowerCase(Locale.ROOT);
        final List<int[]> out = new ArrayList<>(8);
        for (final int enchant : EnchantingData.IN_TABLE_ORDER) {
            if (!book && !primaryContains(enchant, itemName)) {
                continue;
            }
            final int maxLevel = EnchantingData.MAX_LEVEL[enchant];
            for (int lvl = maxLevel; lvl >= 1; lvl--) {
                final int min = EnchantingData.MIN_BASE[enchant]
                        + EnchantingData.MIN_PER[enchant] * (lvl - 1);
                final int max = EnchantingData.MAX_BASE[enchant]
                        + EnchantingData.MAX_PER[enchant] * (lvl - 1);
                if (level >= min && level <= max) {
                    out.add(new int[] {enchant, lvl, EnchantingData.WEIGHT[enchant]});
                    break;
                }
            }
        }
        return out;
    }

    private static int[] weighted(final Random rnd, final List<int[]> list) {
        int total = 0;
        for (final int[] e : list) {
            total += e[2];
        }
        if (total <= 0) {
            return null;
        }
        int pick = rnd.nextInt(total);
        for (final int[] e : list) {
            pick -= e[2];
            if (pick < 0) {
                return e;
            }
        }
        return null;
    }

    /** {@code EnchantmentHelper.selectEnchantment}（seed 已由调用方设为 seed + slot）。 */
    private static List<int[]> select(final Random rnd, final ItemStack stack, final int cost) {
        final List<int[]> out = new ArrayList<>(4);
        final int enchantability = enchantability(stack);
        if (enchantability <= 0) {
            return out;
        }
        int level = cost + 1 + rnd.nextInt(enchantability / 4 + 1)
                + rnd.nextInt(enchantability / 4 + 1);
        final float factor = (rnd.nextFloat() + rnd.nextFloat() - 1.0F) * 0.15F;
        level = Math.max(1, Math.round(level + level * factor));
        final boolean book = stack.getType() == Material.BOOK;
        final List<int[]> avail = available(level, stack, book);
        if (avail.isEmpty()) {
            return out;
        }
        final int[] first = weighted(rnd, avail);
        if (first != null) {
            out.add(first);
        }
        int guard = 0;
        while (rnd.nextInt(50) <= level && guard++ < 64) {
            if (!out.isEmpty()) {
                final int last = out.get(out.size() - 1)[0];
                avail.removeIf(candidate -> !compatible(last, candidate[0]));
            }
            if (avail.isEmpty()) {
                break;
            }
            final int[] next = weighted(rnd, avail);
            if (next != null) {
                out.add(next);
            }
            level /= 2;
        }
        return out;
    }

    private static int costFor(final Random rnd, final int slot, final int power) {
        int p = Math.min(15, Math.max(0, power));
        final int i = rnd.nextInt(8) + 1 + (p >> 1) + rnd.nextInt(p + 1);
        if (slot == 0) {
            return Math.max(i / 3, 1);
        }
        if (slot == 1) {
            return i * 2 / 3 + 1;
        }
        return Math.max(i, p * 2);
    }

    /**
     * 附魔台报价：[cost0, clue0, level0, cost1, clue1, level1, cost2, clue2, level2]；
     * clue = 线缆附魔注册表 id（-1 = 无报价），cost = 0 表示无报价。
     */
    static int[] offers(final int itemId, final byte[] payload, final int power, final long seed) {
        final int[] none = {0, -1, -1, 0, -1, -1, 0, -1, -1};
        final ItemStack stack = decode(itemId, payload);
        if (stack == null || stack.getAmount() != 1 || stack.getType() == Material.AIR
                || stack.getType() == Material.ENCHANTED_BOOK) {
            return none;
        }
        if (enchantability(stack) <= 0) {
            return none;
        }
        final Random rnd = new Random(seed);
        final int[] costs = new int[3];
        final int[] clue = {-1, -1, -1};
        final int[] levels = {-1, -1, -1};
        for (int slot = 0; slot < 3; slot++) {
            final int c = costFor(rnd, slot, power);
            costs[slot] = c < slot + 1 ? 0 : c;
        }
        for (int slot = 0; slot < 3; slot++) {
            if (costs[slot] <= 0) {
                continue;
            }
            rnd.setSeed(seed + slot);
            final List<int[]> list = select(rnd, stack, costs[slot]);
            if (!list.isEmpty()) {
                final int[] pick = list.get(rnd.nextInt(list.size()));
                clue[slot] = pick[0];
                levels[slot] = pick[1];
            }
        }
        return new int[] {costs[0], clue[0], levels[0], costs[1], clue[1], levels[1],
                costs[2], clue[2], levels[2]};
    }

    /**
     * 应用附魔（服务端权威）：校验等级/经验与成本 → 按同一 seed+slot 复算附魔列表 → 写入物品
     * 组件（书 → 附魔书）→ 扣等级（vanilla {@code onEnchantmentPerformed} 语义）。
     *
     * @return 5 字节头 + 新 payload：头 = BE32(结果物品网络 id) + u8(是否消耗青金石 0/1)；
     *         {@code null} = 拒绝（无玩家/非可附魔物品/等级不足/附魔列表为空/编码失败）。
     */
    static byte[] apply(final int entityId, final int slot, final int itemId,
                        final byte[] payload, final long seed, final int cost) {
        if (slot < 0 || slot > 2 || cost <= 0) {
            return null;
        }
        final McPlayer player = PlayerRegistry.get(entityId);
        if (player == null) {
            return null;
        }
        final ItemStack stack = decode(itemId, payload);
        if (stack == null || stack.getAmount() != 1 || stack.getType() == Material.AIR
                || stack.getType() == Material.ENCHANTED_BOOK) {
            return null;
        }
        if (enchantability(stack) <= 0) {
            return null;
        }
        final boolean creative = player.getGameMode() == GameMode.CREATIVE;
        final int need = slot + 1;
        final int level = player.getLevel();
        if (!creative && (level < need || level < cost)) {
            return null;
        }
        final Random rnd = new Random(seed);
        rnd.setSeed(seed + slot);
        final List<int[]> list = select(rnd, stack, cost);
        if (list.isEmpty()) {
            return null;
        }
        ItemStack result = stack.clone();
        final ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return null;
        }
        for (final int[] e : list) {
            final Enchantment enchantment = Enchantment.getByName(EnchantingData.KEYS[e[0]]);
            if (enchantment == null) {
                return null;
            }
            meta.addEnchant(enchantment, e[1], true);
        }
        if (!result.setItemMeta(meta)) {
            return null;
        }
        if (stack.getType() == Material.BOOK) {
            final ItemStack enchanted = new ItemStack(Material.ENCHANTED_BOOK, 1);
            if (!enchanted.setItemMeta(meta)) {
                return null;
            }
            result = enchanted;
        }
        final int resultId = ItemRegistryIds.idOf(result.getType());
        if (resultId <= 0) {
            return null;
        }
        final byte[] outPayload;
        try {
            outPayload = ContainerStackCodec.encodeDiskStack(result);
        } catch (final RuntimeException invalid) {
            return null;
        }
        // vanilla onEnchantmentPerformed：experienceLevel -= need；<0 时钳到 0 并清空进度/总经验。
        final int after = level - need;
        if (after < 0) {
            player.setLevel(0);
            player.setExp(0.0F);
            player.setTotalExperience(0);
        } else {
            player.setLevel(after);
        }
        final byte[] out = new byte[5 + outPayload.length];
        out[0] = (byte) (resultId >>> 24);
        out[1] = (byte) (resultId >>> 16);
        out[2] = (byte) (resultId >>> 8);
        out[3] = (byte) resultId;
        out[4] = (byte) (creative ? 0 : 1);
        System.arraycopy(outPayload, 0, out, 5, outPayload.length);
        return out;
    }

    private EnchantingRules() {
    }
}
