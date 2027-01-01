package com.mcchajian.rt.inventory;

import com.mcchajian.rt.mixin.RealShadowRuntime;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * 第 48 轮（B3-2）：真实方块采集规则（硬度 + 工具正确性 + 挖掘耗时）。
 *
 * <p>数据来自真实 1.21.11 服务端导出（{@link BlockHarvestData}）：原版 1166 方块的
 * {@code requiresCorrectToolForDrops}/硬度 + 38 个原版工具的 TOOL 组件规则（按序匹配、
 * 已展开为方块 id 集合）。
 *
 * <ul>
 *   <li>掉落门控：{@code requiresCorrectToolForDrops} 为真且主手工具不是正确工具 →
 *       不掉落（{@link #isCorrectTool}）；原版工具对原版/模组方块走真实规则，
 *       模组方块按 {@code mineable/<kind>} + {@code needs_*_tool} 层级判断。</li>
 *   <li>挖掘耗时：{@link #breakTicks} 按真实公式
 *       {@code ticks = ceil(hardness * (canHarvest ? 30 : 100) / speed)}（speed 取
 *       {@code max(1, toolSpeed)}），供 0x05 破坏进度动画按真实速度推进。</li>
 * </ul>
 *
 * <p>模组手持物品只有运行时 id（无物品类/组件模型）：按 id 形状识别工具类型与材质层级
 * （wooden/stone/iron/diamond/netherite/gold/copper + pickaxe/axe/shovel/hoe），属于
 * 明确的启发式近似（审计 B3-2 边界）。
 */
public final class BlockHarvest {
    private BlockHarvest() {}

    /** 主手物品的采集视图（不可变；空手用 {@link #EMPTY}）。 */
    public static final class Held {
        public final boolean present;
        public final boolean mod;
        public final String vanillaName;  // e.g. "diamond_pickaxe"
        public final String kind;         // pickaxe/axe/shovel/hoe/sword/shears/mace/trident/...
        public final int tier;            // 0 wood/gold, 1 stone/copper, 2 iron, 3 diamond, 4 netherite
        final BlockHarvestData.Tool tool; // 原版工具的规则表；非工具/模组物品为 null

        Held(final boolean present, final boolean mod, final String vanillaName,
             final String kind, final int tier, final BlockHarvestData.Tool tool) {
            this.present = present;
            this.mod = mod;
            this.vanillaName = vanillaName;
            this.kind = kind;
            this.tier = tier;
            this.tool = tool;
        }
    }

    public static final Held EMPTY = new Held(false, false, null, null, -1, null);

    private static final float[] TIER_SPEED = {2.0f, 4.0f, 6.0f, 8.0f, 9.0f};

    // The vanilla component rule set is immutable and keyed only by material. The
    // original stack remains the source of instance-specific enchantments.
    private static final class Vanilla {
        static final AtomicReferenceArray<Held> CACHE = new AtomicReferenceArray<>(Material.values().length);

        static Held lookup(Material type) {
            int i = type.ordinal();
            Held found = CACHE.get(i);
            if (found != null) return found;
            String name = type.name().toLowerCase(Locale.ROOT);
            Held computed = new Held(true, false, name, kindOfName(name), tierOfName(name, 0),
                    BlockHarvestData.TOOLS.get(name));
            return CACHE.compareAndSet(i, null, computed) ? computed : CACHE.get(i);
        }
    }

    /** Item#mineBlock uses the TOOL component. Shears replace the hardness test with #fire. */
    public static int damagePerBlock(final ItemStack stack, final String blockId, final int state) {
        final Held held = heldOf(stack);
        if (held.tool == null || held.tool.damagePerBlock <= 0 || blockId == null) return 0;
        if (stack.getType() == Material.SHEARS) {
            if ("minecraft:fire".equals(blockId) || "minecraft:soul_fire".equals(blockId)) return 0;
        } else if (hardness(blockId, state) <= 0) return 0;
        return held.tool.damagePerBlock;
    }

    /** 解析主手物品；null/空 → {@link #EMPTY}。 */
    public static Held heldOf(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return EMPTY;
        }
        if (stack.isModItem()) {
            final String modId = stack.getModItemId();
            final String kind = kindOfName(modId);
            final int tier = tierOfName(modId, 2);
            return new Held(true, true, null, kind, tier, null);
        }
        return Vanilla.lookup(stack.getType());
    }

    private static String kindOfName(final String raw) {
        if (raw == null) return null;
        final String s = raw.toLowerCase(Locale.ROOT);
        final int colon = s.indexOf(':');
        final String path = colon >= 0 ? s.substring(colon + 1) : s;
        if (path.equals("shears")) return "shears";
        if (path.endsWith("_pickaxe") || path.equals("pickaxe")) return "pickaxe";
        if (path.endsWith("_axe") || path.equals("axe")) return "axe";
        if (path.endsWith("_shovel") || path.equals("shovel")) return "shovel";
        if (path.endsWith("_hoe") || path.equals("hoe")) return "hoe";
        if (path.endsWith("_sword") || path.equals("sword")) return "sword";
        if (path.endsWith("_mace") || path.equals("mace")) return "mace";
        if (path.equals("trident")) return "trident";
        return null;
    }

    private static int tierOfName(final String raw, final int fallback) {
        if (raw == null) return fallback;
        final String s = raw.toLowerCase(Locale.ROOT);
        final int colon = s.indexOf(':');
        final String path = colon >= 0 ? s.substring(colon + 1) : s;
        if (path.startsWith("netherite_") || path.contains("netherite")) return 4;
        if (path.startsWith("diamond_") || path.contains("diamond")) return 3;
        if (path.startsWith("iron_") || path.contains("iron")) return 2;
        if (path.startsWith("stone_") || path.startsWith("copper_") || path.contains("stone")
                || path.contains("copper")) return 1;
        if (path.startsWith("wooden_") || path.startsWith("golden_") || path.contains("wood")
                || path.contains("gold")) return 0;
        return fallback;
    }

    /** blockId 的 vanilla 路径（"minecraft:stone" → "stone"）；非 minecraft 命名空间返回 null。 */
    public static String vanillaPath(final String blockId) {
        if (blockId == null) return null;
        return blockId.startsWith("minecraft:") ? blockId.substring("minecraft:".length()) : null;
    }

    /** 方块硬度（destroySpeed）；-1 = 不可破坏/未知。 */
    public static float hardness(final String blockId, final int state) {
        final String path = vanillaPath(blockId);
        if (path != null) {
            final Float h = BlockHarvestData.HARDNESS.get(path);
            if (h != null) return h.floatValue();
        }
        return RealShadowRuntime.runtimeBlockStateHardness(state);
    }

    /** 是否要求正确工具才掉落（requiresCorrectToolForDrops）。 */
    public static boolean requiresCorrectTool(final String blockId, final int state) {
        final String path = vanillaPath(blockId);
        if (path != null) {
            return BlockHarvestData.REQUIRES_TOOL.contains(path);
        }
        return RealShadowRuntime.runtimeBlockStateRequiresTool(state);
    }

    /** Material overloads avoid adding and immediately removing the vanilla namespace. */
    public static float hardness(Material block) {
        return BlockHarvestData.HARDNESS.getOrDefault(block.getKey().getKey(), -1.0f);
    }

    public static boolean isCorrectTool(Material block, Held held) {
        return correctForVanilla(block.getKey().getKey(), held);
    }

    private static boolean correctForVanilla(String path, Held held) {
        if (!BlockHarvestData.REQUIRES_TOOL.contains(path)) return true;
        if (held == null || !held.present) return false;
        if (held.mod) return modToolCorrectForVanilla(held, path);
        return held.tool != null && toolCorrect(held.tool, path);
    }

    /** 主手工具对方块是否为"正确工具"（掉落门控；未要求工具时恒 true）。 */
    public static boolean isCorrectTool(final String blockId, final int state, final Held held) {
        final String path = vanillaPath(blockId);
        if (path != null) return correctForVanilla(path, held);
        if (!requiresCorrectTool(blockId, state)) return true;
        if (held == null || !held.present) return false;
        // 模组方块：mineable/<kind> + needs_*_tool 层级
        if (held.kind == null) {
            return false;
        }
        final String needKind = RealShadowRuntime.runtimeBlockToolType(blockId);
        final int needTier = RealShadowRuntime.runtimeBlockToolTier(blockId);
        if (needKind != null) {
            if (!needKind.equals(held.kind)) return false;
        } else if ("sword".equals(held.kind) || "mace".equals(held.kind)
                || "trident".equals(held.kind) || "shears".equals(held.kind)) {
            return false;  // 没有 mineable 标签的模组方块：剑/锤/三叉戟/剪刀不算通用工具
        }
        return held.tier >= needTier;
    }

    private static boolean modToolCorrectForVanilla(final Held held, final String path) {
        if (held.kind == null) {
            return false;
        }
        final String needKind = BlockHarvestData.TOOL_KIND.get(path);
        final int needTier = BlockHarvestData.TOOL_TIER.getOrDefault(path, Integer.valueOf(0)).intValue();
        if (needKind != null && !needKind.equals(held.kind)) {
            return false;
        }
        if (needKind == null && ("sword".equals(held.kind) || "mace".equals(held.kind)
                || "trident".equals(held.kind) || "shears".equals(held.kind))) {
            return false;
        }
        return held.tier >= needTier;
    }

    private static boolean toolMatches(final BlockHarvestData.Tool tool, final String path) {
        for (final BlockHarvestData.Rule rule : tool.rules) {
            if (rule.blocks.contains(path)) {
                return true;
            }
        }
        return false;
    }

    private static boolean toolCorrect(final BlockHarvestData.Tool tool, final String path) {
        for (final BlockHarvestData.Rule rule : tool.rules) {
            if (rule.hasCorrect && rule.blocks.contains(path)) {
                return rule.correct;
            }
        }
        return false;
    }

    private static float toolSpeed(final BlockHarvestData.Tool tool, final String path) {
        for (final BlockHarvestData.Rule rule : tool.rules) {
            if (rule.hasSpeed && rule.blocks.contains(path)) {
                return rule.speed;
            }
        }
        return tool.defaultSpeed;
    }

    public static float miningSpeed(Material block, Held held) {
        return vanillaSpeed(block.getKey().getKey(), held);
    }

    private static float vanillaSpeed(String path, Held held) {
        if (held != null && held.present) {
            if (held.mod) {
                if (held.kind == null) return 1.0f;
                final String needKind = BlockHarvestData.TOOL_KIND.get(path);
                if (needKind != null && !needKind.equals(held.kind)) return 1.0f;
                if (needKind == null && ("sword".equals(held.kind) || "mace".equals(held.kind)
                        || "trident".equals(held.kind) || "shears".equals(held.kind))) {
                    return 1.0f;
                }
                return tierSpeed(held.tier);
            }
            if (held.tool != null) {
                final float s = toolSpeed(held.tool, path);
                return s > 1.0f ? s : 1.0f;
            }
        }
        return 1.0f;
    }

    /** 有效挖掘速度（等价于原版 {@code Player.getDestroySpeed}：工具速度 > 1 才生效，否则 1）。 */
    public static float miningSpeed(final String blockId, final int state, final Held held) {
        final String path = vanillaPath(blockId);
        if (path != null) return vanillaSpeed(path, held);
        // 模组方块：工具类型与 mineable/<kind> 一致时使用工具材质速度
        if (held != null && held.present && held.kind != null) {
            final String needKind = RealShadowRuntime.runtimeBlockToolType(blockId);
            if (needKind != null ? needKind.equals(held.kind)
                    : !("sword".equals(held.kind) || "mace".equals(held.kind)
                        || "trident".equals(held.kind) || "shears".equals(held.kind))) {
                return held.mod ? tierSpeed(held.tier) : vanillaToolSpeed(held.vanillaName, held.tier);
            }
        }
        return 1.0f;
    }

    private static float tierSpeed(final int tier) {
        if (tier < 0) return 1.0f;
        return TIER_SPEED[Math.min(tier, TIER_SPEED.length - 1)];
    }

    private static float vanillaToolSpeed(final String vanillaName, final int tier) {
        if (vanillaName == null) return tierSpeed(tier);
        if (vanillaName.startsWith("golden_")) return 12.0f;
        if (vanillaName.startsWith("wooden_")) return 2.0f;
        return tierSpeed(tier);
    }

    /**
     * 真实挖掘耗时（tick）：{@code ceil(hardness * (canHarvest ? 30 : 100) / speed)}。
     *
     * @return {@code >= 0} 预期 tick（0 = 瞬间破坏）；{@code -1} 不可破坏（hardness < 0）。
     */
    public static int breakTicks(final String blockId, final int state, final Held held) {
        final float hardness = hardness(blockId, state);
        if (hardness < 0.0f) {
            return -1;
        }
        if (hardness == 0.0f) {
            return 0;
        }
        boolean correct = true;
        if (requiresCorrectTool(blockId, state)) {
            correct = isCorrectTool(blockId, state, held);
        }
        float speed = miningSpeed(blockId, state, held);
        if (speed <= 1.0f) {
            speed = 1.0f;
        }
        final float perTick = speed / hardness / (correct ? 30.0f : 100.0f);
        return ticksForProgress(perTick);
    }

    public static int ticksForProgress(float perTick) {
        if (Float.isInfinite(perTick) && perTick > 0) return 0;
        if (!(perTick > 0.0f)) {
            return -1;
        }
        final int ticks = (int) Math.ceil(1.0 / perTick - 1.0e-4);
        return Math.max(1, ticks);
    }
}
