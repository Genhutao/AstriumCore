package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.player.PlayerRegistry;

/**
 * 铁砧真实规则（1.21.11 {@code AnvilMenu.createResult/onTake} 的子集，全部用真实数据）：
 * 重命名（0x2F）、材料修理（{@link AnvilData} 标签表）、同物品耐久合并、附魔合并/冲突、
 * 经验成本与扣级。修理材料计数 {@code repairItemCountCost} 与 {@code onlyRenaming} 随结果
 * 头一起返回，供 native 在取走结果时正确消耗右槽。
 *
 * <p>边界（如实）：不持久化 {@code repair_cost}（累积修理惩罚）→ 成本不含既往工作惩罚；
 * 不建模铁砧 12% 损坏概率；左槽按单件放置（避免原版"整叠重命名"的副本语义歧义）。
 */
final class AnvilRules {

    private static final int FLAG_ONLY_RENAME = 0x01;
    private static final Map<String, List<String>> REPAIR = buildRepair();
    private static final Map<String, Integer> ENCHANT_ID = buildEnchantIds();

    private static Map<String, List<String>> buildRepair() {
        final Map<String, List<String>> out = new HashMap<>();
        for (int i = 0; i < AnvilData.REPAIR_KEYS.length; i++) {
            final List<String> mats = new ArrayList<>();
            final String row = AnvilData.REPAIR_ROWS[i];
            if (row != null && !row.isEmpty()) {
                for (final String part : row.split(",")) {
                    if (!part.isEmpty()) {
                        mats.add(part);
                    }
                }
            }
            out.put(AnvilData.REPAIR_KEYS[i], mats);
        }
        return out;
    }

    private static Map<String, Integer> buildEnchantIds() {
        final Map<String, Integer> out = new HashMap<>();
        for (int i = 0; i < EnchantingData.KEYS.length; i++) {
            out.put(EnchantingData.KEYS[i], Integer.valueOf(i));
        }
        return out;
    }

    private static ItemStack decode(final int itemId, final byte[] payload, final int count) {
        if (itemId <= 0 || count <= 0) {
            return null;
        }
        final String name = ItemRegistryIds.nameOf(itemId);
        if (name == null || name.isEmpty()) {
            return null;
        }
        try {
            return ContainerStackCodec.decodeDiskStack(name.toLowerCase(Locale.ROOT), count,
                    payload == null ? new byte[0] : payload);
        } catch (final RuntimeException invalid) {
            return null;
        }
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

    private static int maxDamage(final ItemStack stack) {
        return ItemComponentDefaults.maxDamage(stack.getType());
    }

    private static int damage(final ItemStack stack) {
        final short d = stack.getDurability();
        return d < 0 ? 0 : d;
    }

    private static void setMetaDamage(final ItemMeta meta, final int d) {
        if (meta instanceof org.bukkit.inventory.meta.Damageable dmg) {
            if (d > 0) {
                dmg.setDamage(d);
            } else {
                dmg.resetDamage();
            }
        }
    }

    private static boolean compatible(final int a, final int b) {
        if (a == b) {
            return true;
        }
        return !commaContains(EnchantingData.CONFLICTS[a], EnchantingData.KEYS[b])
                && !commaContains(EnchantingData.CONFLICTS[b], EnchantingData.KEYS[a]);
    }

    private static boolean supported(final int enchant, final ItemStack stack) {
        if (stack.getType() == Material.ENCHANTED_BOOK) {
            return true;
        }
        return commaContains(EnchantingData.SUPPORTED[enchant],
                stack.getType().name().toLowerCase(Locale.ROOT));
    }

    private static byte[] pack(final int resultId, final int cost, final int consumeRight,
                               final boolean onlyRename, final byte[] payload) {
        final byte[] body = payload == null ? new byte[0] : payload;
        final byte[] out = new byte[13 + body.length];
        out[0] = (byte) (resultId >>> 24);
        out[1] = (byte) (resultId >>> 16);
        out[2] = (byte) (resultId >>> 8);
        out[3] = (byte) resultId;
        out[4] = (byte) (cost >>> 24);
        out[5] = (byte) (cost >>> 16);
        out[6] = (byte) (cost >>> 8);
        out[7] = (byte) cost;
        out[8] = (byte) (consumeRight >>> 24);
        out[9] = (byte) (consumeRight >>> 16);
        out[10] = (byte) (consumeRight >>> 8);
        out[11] = (byte) consumeRight;
        out[12] = (byte) (onlyRename ? FLAG_ONLY_RENAME : 0);
        System.arraycopy(body, 0, out, 13, body.length);
        return out;
    }

    private static byte[] none() {
        return pack(0, -1, 0, false, null);
    }

    /**
     * 求值：返回 13 字节头 + 结果 payload；头 = BE32(result item id, 0=无结果) +
     * BE32(cost, -1=无结果) + BE32(consumeRight) + u8 flags(bit0=onlyRenaming)。
     */
    static byte[] evaluate(final int leftId, final byte[] leftPayload, final int rightId,
                           final byte[] rightPayload, final int rightCount, final String rename,
                           final boolean hasName, final boolean creative) {
        final ItemStack left = decode(leftId, leftPayload, 1);
        if (left == null || left.getType() == Material.AIR || left.getAmount() != 1) {
            return none();
        }
        final ItemStack right = rightId > 0 ? decode(rightId, rightPayload, rightCount) : null;
        final boolean hasRight = right != null && right.getType() != Material.AIR;
        final boolean rightIsBook = hasRight && right.getType() == Material.ENCHANTED_BOOK;
        final String leftName = left.getType().name().toLowerCase(Locale.ROOT);

        ItemStack result = left.clone();
        final ItemMeta leftMeta = result.getItemMeta();
        if (leftMeta == null) {
            return none();
        }
        int cost = 1;
        int work = 0;
        int nameWork = 0;
        int repairCount = 0;
        final int maxD = maxDamage(left);
        final int leftDamage = damage(left);
        final List<Enchantment> existing = new ArrayList<>(leftMeta.getEnchants().keySet());

        if (hasRight) {
            final List<String> mats = REPAIR.get(leftName);
            boolean repaired = false;
            if (maxD > 0 && mats != null && mats.contains(right.getType().name().toLowerCase(Locale.ROOT))) {
                int cur = leftDamage;
                int min = Math.min(cur, maxD / 4);
                if (min <= 0) {
                    return none();
                }
                int used = 0;
                while (min > 0 && used < right.getAmount()) {
                    cur -= min;
                    used++;
                    work++;
                    min = Math.min(cur, maxD / 4);
                }
                setMetaDamage(leftMeta, cur);
                repairCount = used;
                repaired = true;
            }
            if (!repaired) {
                final boolean sameItem = left.getType() == right.getType() && maxD > 0;
                if (!rightIsBook && !sameItem) {
                    return none();
                }
                if (maxD > 0 && !rightIsBook) {
                    final int leftRemain = maxD - leftDamage;
                    final int rightRemain = Math.max(0, maxDamage(right) - damage(right));
                    final int bonus = rightRemain + maxD * 12 / 100;
                    final int nextDamage = Math.max(0, maxD - (leftRemain + bonus));
                    if (nextDamage < leftDamage) {
                        setMetaDamage(leftMeta, nextDamage);
                        work += 2;
                    }
                }
                // 附魔合并（AnvilMenu.createResult 的 mutable 规则）
                final Map<Enchantment, Integer> merged = new LinkedHashMap<>(leftMeta.getEnchants());
                final Map<Enchantment, Integer> rightEnch;
                final ItemMeta rightMeta = right.getItemMeta();
                rightEnch = rightMeta == null ? new LinkedHashMap<>()
                        : new LinkedHashMap<>(rightMeta.getEnchants());
                boolean anyOk = false;
                boolean anyBad = false;
                for (final Map.Entry<Enchantment, Integer> e : rightEnch.entrySet()) {
                    final Enchantment ench = e.getKey();
                    final Integer enchId = ENCHANT_ID.get(ench.getKey().getKey());
                    if (enchId == null) {
                        continue;  // 未知附魔（无注册表 id）：不参与合并
                    }
                    final int lvl = e.getValue().intValue();
                    final int current = merged.getOrDefault(ench, 0).intValue();
                    int next = current == lvl ? lvl + 1 : Math.max(lvl, current);
                    boolean can = creative || supported(enchId.intValue(), left);
                    for (final Enchantment other : existing) {
                        if (other.equals(ench)) {
                            continue;
                        }
                        final Integer otherId = ENCHANT_ID.get(other.getKey().getKey());
                        if (otherId != null && !compatible(enchId.intValue(), otherId.intValue())) {
                            can = false;
                            work++;
                        }
                    }
                    if (!can) {
                        anyBad = true;
                        continue;
                    }
                    anyOk = true;
                    next = Math.min(next, ench.getMaxLevel());
                    merged.put(ench, Integer.valueOf(next));
                    int anvilCost = EnchantingData.ANVIL_COST[enchId.intValue()];
                    if (rightIsBook || right.getType() == Material.BOOK) {
                        anvilCost = Math.max(1, anvilCost / 2);
                    }
                    work += anvilCost * next;
                    if (left.getAmount() > 1) {
                        work = 40;
                    }
                }
                if (anyBad && !anyOk) {
                    return none();
                }
                leftMeta.removeEnchantments();
                for (final Map.Entry<Enchantment, Integer> e : merged.entrySet()) {
                    leftMeta.addEnchant(e.getKey(), e.getValue().intValue(), true);
                }
            }
        }

        // 重命名（vanilla itemName 规则：有文本 → 改/设自定义名；空白或未发文本 → 去掉自定义名）
        final String trimmed = rename == null ? "" : rename.trim();
        final boolean hasCustom = leftMeta.hasDisplayName();
        final String currentName = hasCustom ? leftMeta.getDisplayName() : null;
        if (hasName && !trimmed.isEmpty()) {
            if (!trimmed.equals(currentName)) {
                nameWork = 1;
                work += 1;
                leftMeta.setDisplayName(trimmed);
            }
        } else if (hasCustom) {
            nameWork = 1;
            work += 1;
            leftMeta.setDisplayName(null);
        }

        if (work <= 0) {
            return none();
        }
        boolean onlyRename = nameWork == work && nameWork > 0;
        int total = work;  // 既往工作惩罚（repair_cost）未持久化 → l=0
        if (total < 0) {
            total = 0;
        }
        if (onlyRename && total >= 40) {
            total = 39;
        }
        if (total >= 40 && !creative) {
            return none();
        }
        if (!result.setItemMeta(leftMeta)) {
            return none();
        }
        final int resultId = ItemRegistryIds.idOf(result.getType());
        if (resultId <= 0) {
            return none();
        }
        final byte[] payload;
        try {
            payload = ContainerStackCodec.encodeDiskStack(result);
        } catch (final RuntimeException invalid) {
            return none();
        }
        int consumeRight = 0;
        if (hasRight) {
            consumeRight = repairCount > 0 ? repairCount : (onlyRename ? 0 : 1);
        }
        return pack(resultId, total, consumeRight, onlyRename, payload);
    }

    /** 取走结果前的等级检查：创造模式或 level >= cost。 */
    static boolean canTake(final int entityId, final int cost) {
        final McPlayer player = PlayerRegistry.get(entityId);
        if (player == null || cost < 0) {
            return false;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return true;
        }
        return player.getLevel() >= cost;
    }

    /** 取走结果：非创造扣 cost 级（vanilla giveExperienceLevels(-cost)：<0 钳 0 并清空进度/总经验）。 */
    static boolean take(final int entityId, final int cost) {
        final McPlayer player = PlayerRegistry.get(entityId);
        if (player == null || cost < 0) {
            return false;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return true;
        }
        final int after = player.getLevel() - cost;
        if (after < 0) {
            player.setLevel(0);
            player.setExp(0.0F);
            player.setTotalExperience(0);
        } else {
            player.setLevel(after);
        }
        return true;
    }

    private AnvilRules() {
    }
}
