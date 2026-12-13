// ============================================================================
//  tools/codegen/lootgen/probe/ReplaceableProbe.java
//
//  构建期探针（铁律第四条：数据从 NMS 导出，不猜）：从 Paper/Mojang 1.21.11
//  服务端 jar 的真实 NMS 对象导出「每个 block-state 是否可被放置替换」：
//
//    A) 无参版本 `BlockState.canBeReplaced()` —— 逐 state 的权威 replaceable 位。
//       Bukkit `Block#isReplaceable()`（Paper CraftBlock）逐字节就是这一个调用：
//         getNMS().canBeReplaced()Z
//       （javap 实测 org.bukkit.craftbukkit.block.CraftBlock#isReplaceable）。
//
//    B) 带上下文版本 `BlockState.canBeReplaced(BlockPlaceContext)` ——
//       vanilla `BlockPlaceContext.canPlace()` 真实用的谓词（目标方块必须
//       canBeReplaced(context)）。11 个方块类重写了它（slab/snow/candle/
//       sea_pickle/turtle_egg/vine/glow_lichen/wildflowers/leaf_litter/
//       pitcher_crop/scaffolding 等），用于「同类方块合并」；其余方块默认回落到 A。
//
//  上下文怎么造（与 vanilla `BlockPlaceContext.at(ctx, pos, direction)` 完全同构）：
//    · 目标位置 P 的 state = 被检查的 state（FakeLevel.getBlockState(P) 返回它）；
//    · hash 结果 direction = face (0..5 = Direction.get3DDataValue())；
//    · item = 该方块自己的物品（`block.asItem()`，NMS 合并逻辑比较的就是
//      `context.getItemInHand().is(block.asItem())`）；player = null
//      （UseOnContext 对 player 为 null 有显式保护：isSecondaryUseActive/getRotation
//      都先判 null，javap 实测）。
//    · FakeLevel 复用 `PlacementProbe.FakeLevel`（同一份「空气世界」实现，
//      仅 P 处返回被测 state），与 placement_rules 导出完全同一环境。
//
//  输出 TSV（5 列；header + 每方块一行 + 诊断行）：
//    # version=1.21.11 blocks=1166 states=29671 baseBlocks=.. baseStates=..
//    # ctxBlocks=.. ctxStates=.. overrideBlocks=.. overrideClasses=..
//    # fields: name \t stateMin \t stateMax \t baseRLE \t ctxMaskRLE
//    <name> \t <min> \t <max> \t count:0/1,... \t count:mask,...   (mask 0..63)
//    # OVR <blockName> <declaringClass>      (重写了 canBeReplaced(context) 的方块)
//    # CROSS <family> <blockName> <state> <mask>   (非本方物品也能替换：应为 0 条)
//
//  用法：
//    ReplaceableProbe <out.tsv>
// ============================================================================
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class ReplaceableProbe {

    private static final int P_X = 8;
    private static final int P_Y = -59;
    private static final int P_Z = 8;

    // 与 Direction.get3DDataValue() 同序：0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST。
    // 注意：这些必须**在 Bootstrap.bootStrap() 之后**局部构造 —— 写成 static final
    // 字段会让 Item/Direction 类初始化早于 bootstrap（BuiltInRegistries 提前注册 → 崩；
    // 与 BlockPropsProbe 头注释记录的同一环境陷阱）。

    public static void main(final String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("用法：ReplaceableProbe <out.tsv>");
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        initPaperGlobalConfiguration();

        final Direction[] byFace = {
            Direction.DOWN, Direction.UP, Direction.NORTH,
            Direction.SOUTH, Direction.WEST, Direction.EAST,
        };
        // 交叉核对用的「外来物品」：非本方物品时合并判定必须为 false。
        // native 位平面用的代表「外来物品」（非本方物品）。
        final ItemStack[] foreign = {new ItemStack(Items.STONE)};
        // 一致性审计用的另外 3 种外来物品（应给出与代表物品相同的掩码）。
        final ItemStack[] foreignAudit = {
            new ItemStack(Items.DIRT),
            new ItemStack(Items.OAK_SLAB),
            new ItemStack(Items.TORCH),
        };

        final PlacementProbe.FakeLevel level = createFakeLevel();
        final BlockPos pos = new BlockPos(P_X, P_Y, P_Z);

        final StringBuilder out = new StringBuilder(1 << 20);
        final List<String> ovr = new ArrayList<>();
        final List<String> incons = new ArrayList<>();
        int blocks = 0;
        int statesTotal = 0;
        int baseBlocks = 0;
        int baseStates = 0;
        int ctxBlocks = 0;
        int ctxStates = 0;
        int overrideBlocks = 0;
        int foreignBlocks = 0;
        int foreignStates = 0;
        int inconsistentForeign = 0;

        for (final Block block : BuiltInRegistries.BLOCK) {
            final String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
            final List<BlockState> states = block.getStateDefinition().getPossibleStates();
            final int count = states.size();
            if (count == 0) {
                throw new IllegalStateException(name + " 没有 state");
            }
            ++blocks;
            statesTotal += count;

            final boolean[] base = new boolean[count];
            final int[] mask = new int[count];
            final int[] foreignMask = new int[count];
            final ItemStack self = new ItemStack(block.asItem());

            for (int i = 0; i < count; ++i) {
                final BlockState state = states.get(i);
                base[i] = state.canBeReplaced();
                mask[i] = ctxMask(level, pos, state, self, byFace);
                foreignMask[i] = ctxMask(level, pos, state, foreign[0], byFace);
            }

            final String cls = overrideClass(block);
            if (cls != null) {
                ++overrideBlocks;
                ovr.add("# OVR " + name + " " + cls);
            }

            final int stateMin = Block.getId(states.get(0));
            final int stateMax = Block.getId(states.get(count - 1));
            if (stateMax - stateMin + 1 != count) {
                throw new IllegalStateException(name + " state id 不连续: " + stateMin
                        + ".." + stateMax + " count=" + count);
            }

            boolean anyBase = false;
            boolean anyCtx = false;
            boolean anyForeign = false;
            for (int i = 0; i < count; ++i) {
                if (base[i]) {
                    anyBase = true;
                    ++baseStates;
                }
                if (mask[i] != 0) {
                    anyCtx = true;
                    ++ctxStates;
                }
                if (foreignMask[i] != 0) {
                    anyForeign = true;
                    ++foreignStates;
                }
            }
            if (anyBase) {
                ++baseBlocks;
            }
            if (anyCtx) {
                ++ctxBlocks;
            }
            if (anyForeign) {
                ++foreignBlocks;
            }

            out.append(name).append('\t').append(stateMin).append('\t')
               .append(stateMax).append('\t')
               .append(rleBase(base)).append('\t').append(rleMask(mask))
               .append('\t').append(rleMask(foreignMask)).append('\n');

            // 外来物品一致性审计：base=false 且 ctxSelf=0，但「非本方物品」可用时
            // （multiface 家族 sculk_vein/glow_lichen：拿任意方块右键直接替换），
            // 用另外 3 种外来物品核对掩码是否与代表物品一致；不一致会破坏 native
            // 「一个代表外来物品位平面」的规则，必须登记（当前预期 0 条）。
            if (!anyBase) {
                for (int i = 0; i < count; ++i) {
                    if (foreignMask[i] == 0 || mask[i] != 0) {
                        continue;
                    }
                    final BlockState state = states.get(i);
                    final int[] audit = new int[3];
                    for (int oi = 0; oi < 3; ++oi) {
                        audit[oi] = ctxMask(level, pos, state, foreignAudit[oi], byFace);
                    }
                    if (audit[0] != foreignMask[i] || audit[1] != foreignMask[i]
                            || audit[2] != foreignMask[i]) {
                        ++inconsistentForeign;
                        incons.add("# INCONSIST " + name + " " + (stateMin + i)
                                + " " + foreignMask[i] + " " + audit[0]
                                + " " + audit[1] + " " + audit[2]);
                    }
                }
            }
        }

        final String version = SharedConstants.getCurrentVersion().name();
        final StringBuilder head = new StringBuilder();
        head.append("# version=").append(version)
            .append(" blocks=").append(blocks)
            .append(" states=").append(statesTotal)
            .append(" baseBlocks=").append(baseBlocks)
            .append(" baseStates=").append(baseStates)
            .append(" contextBlocks=").append(ctxBlocks)
            .append(" contextStates=").append(ctxStates)
            .append(" overrideBlocks=").append(overrideBlocks)
            .append(" overrideClasses=").append(countOverrideClasses())
            .append(" foreignBlocks=").append(foreignBlocks)
            .append(" foreignStates=").append(foreignStates)
            .append(" inconsistentForeign=").append(inconsistentForeign)
            .append('\n');
        head.append("# fields: name\\tstateMin\\tstateMax\\tbaseRLE"
                + "\\tctxSelfRLE\\tctxForeignRLE\n");
        final StringBuilder tail = new StringBuilder();
        for (final String line : ovr) {
            tail.append(line).append('\n');
        }
        for (final String line : incons) {
            tail.append(line).append('\n');
        }
        head.append(out).append(tail);

        final Path outPath = Path.of(args[0]);
        Files.createDirectories(outPath.getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(outPath, StandardCharsets.UTF_8))) {
            w.write(head.toString());
        }
        System.out.println("[replaceable-probe] wrote " + outPath + " lines="
                + (head.toString().split("\n").length) + " overrides=" + overrideBlocks
                + " incons=" + incons.size());
    }

    /** 方块类层次里是否声明了 canBeReplaced(BlockState, BlockPlaceContext)；返回声明类名。 */
    private static String overrideClass(final Block block) {
        Class<?> cls = block.getClass();
        while (cls != null && cls != Block.class) {
            try {
                cls.getDeclaredMethod("canBeReplaced", BlockState.class, BlockPlaceContext.class);
                return cls.getName();
            } catch (final NoSuchMethodException ignored) {
                cls = cls.getSuperclass();
            }
        }
        return null;
    }

    /** 全部方块类的重写去重计数（仅诊断；逐方块重写处已由 OVR 行给出）。 */
    private static int countOverrideClasses() {
        final java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        for (final Block block : BuiltInRegistries.BLOCK) {
            final String cls = overrideClass(block);
            if (cls != null) {
                set.add(cls);
            }
        }
        return set.size();
    }

    /**
     * Paper 1.21.11 在 {@code BlockBehaviour.canBeReplaced(BlockState, BlockPlaceContext)}
     * 的默认实现里调用 {@code BlockState.isDestroyable()}，后者读 Paper 的
     * {@code GlobalConfiguration.get().unsupportedSettings}。纯探针没有启动 Paper 配置
     * 装载（GlobalConfiguration.get() == null -> NPE），这里用 Unsafe 装一个最小桩：
     * 只置 {@code allowPermanentBlockBreakExploits=true}（让 isDestroyable 走短路真值）。
     * 该字段只影响"不可破坏方块（barrier/bedrock/末地传送门框架）是否 destroyable"，
     * 而这些方块的 no-arg canBeReplaced() 恒 false —— 对本探针输出无影响。
     */
    private static void initPaperGlobalConfiguration() throws Exception {
        final Class<?> gc = Class.forName("io.papermc.paper.configuration.GlobalConfiguration");
        final Object instance = allocateInstance(gc);
        final Class<?> unsupported = Class.forName(
                "io.papermc.paper.configuration.GlobalConfiguration$UnsupportedSettings");
        final Object settings = allocateInstance(unsupported);
        final java.lang.reflect.Field allow = unsupported.getField(
                "allowPermanentBlockBreakExploits");
        allow.setBoolean(settings, true);
        final java.lang.reflect.Field us = gc.getField("unsupportedSettings");
        us.set(instance, settings);
        final java.lang.reflect.Field cached = gc.getDeclaredField("instance");
        cached.setAccessible(true);
        cached.set(null, instance);
    }

    /** 用给定物品/六个点击面计算 canBeReplaced(context) 的 6-bit 掩码。 */
    private static int ctxMask(final PlacementProbe.FakeLevel level, final BlockPos pos,
                               final BlockState state, final ItemStack item,
                               final Direction[] byFace) throws Exception {
        setSolid(level, pos, state);
        int mask = 0;
        for (int f = 0; f < byFace.length; ++f) {
            final Direction face = byFace[f];
            final BlockHitResult hit = new BlockHitResult(
                    centerOf(pos, face), face, pos, false);
            final BlockPlaceContext ctx = new BlockPlaceContext(
                    level, null, InteractionHand.MAIN_HAND, item, hit);
            if (state.canBeReplaced(ctx)) {
                mask |= 1 << f;
            }
        }
        return mask;
    }

    private static PlacementProbe.FakeLevel createFakeLevel() throws Exception {
        try {
            return new PlacementProbe.FakeLevel();
        } catch (final Throwable t) {
            System.out.println("[replaceable-probe] FakeLevel ctor unavailable (" + t
                    + ") -> Unsafe.allocateInstance");
            return (PlacementProbe.FakeLevel) allocateInstance(PlacementProbe.FakeLevel.class);
        }
    }

    private static void setSolid(final PlacementProbe.FakeLevel level, final BlockPos pos,
                                 final BlockState state) throws Exception {
        final java.lang.reflect.Field posField =
                PlacementProbe.FakeLevel.class.getDeclaredField("solidPos");
        final java.lang.reflect.Field stateField =
                PlacementProbe.FakeLevel.class.getDeclaredField("solidState");
        posField.setAccessible(true);
        stateField.setAccessible(true);
        posField.set(level, pos);
        stateField.set(level, state);
    }

    private static Object allocateInstance(final Class<?> type) throws Exception {
        final Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        final java.lang.reflect.Field f = unsafeClass.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        final Object unsafe = f.get(null);
        final java.lang.reflect.Method m =
                unsafeClass.getMethod("allocateInstance", Class.class);
        return m.invoke(unsafe, type);
    }

    private static Vec3 centerOf(final BlockPos pos, final Direction face) {
        return new Vec3(pos.getX() + 0.5D + face.getStepX() * 0.5D,
                        pos.getY() + 0.5D + face.getStepY() * 0.5D,
                        pos.getZ() + 0.5D + face.getStepZ() * 0.5D);
    }

    private static String rleBase(final boolean[] values) {
        final StringBuilder sb = new StringBuilder();
        String prev = null;
        int n = 0;
        for (final boolean v : values) {
            final String cur = v ? "1" : "0";
            if (cur.equals(prev)) {
                ++n;
            } else {
                if (prev != null) {
                    sb.append(n).append(':').append(prev).append(',');
                }
                prev = cur;
                n = 1;
            }
        }
        sb.append(n).append(':').append(prev);
        return sb.toString();
    }

    private static String rleMask(final int[] values) {
        final StringBuilder sb = new StringBuilder();
        Integer prev = null;
        int n = 0;
        for (final int v : values) {
            if (prev != null && v == prev) {
                ++n;
            } else {
                if (prev != null) {
                    sb.append(n).append(':').append(prev).append(',');
                }
                prev = v;
                n = 1;
            }
        }
        sb.append(n).append(':').append(prev);
        return sb.toString();
    }
}
