// ============================================================================
//  tools/codegen/lootgen/probe/BlockPropsProbe.java
//
//  构建期探针：从 Paper/Mojang 1.21.11 服务端 jar 的 NMS 真实对象里导出
//  方块行为引擎所需的两类权威数据：
//
//  A) 每方块 + 每 state 的形状/可燃/碰撞属性（BlockPropsProbe 主输出 TSV）
//  B) 掉落表里 `minecraft:block_state_property` 条件的**逐 state 真值**
//     （第二输出：对每个 (block, properties) 请求生成该方块全部 state 的位序列）
//
//  为什么必须跑 NMS 而不是读 JSON：
//    * Block.isBurnable()（Paper 语义）= BlockState.ignitedByLava()
//      （反汇编 CraftBlock#isBurnable）——BlockBehaviour$Properties 的代码字段，
//      客户端 jar / blocks.json 都没有；
//    * getCollisionShape / getShape / blocksMotion / hasCollision 全部逐 state 变化
//      （如 snow layers=1 碰撞为空、layers>=2 非空）；
//    * 掉落表的 `block_state_property` 条件是“state 属性 == 给定值”，
//      属性值 ↔ state id 的枚举顺序只有 NMS 自己知道（blocks.json 只给描述不给映射）；
//    * Block.getLootTable() 的键与方块名可能不同（墙上的火把/告示牌共用基础方块表）。
//
//  输出 A（TSV，11 列）：
//    # version=1.21.11 blocks=<n> states=<n>
//    name \t ignited \t hasCollision \t dropsOverride \t lootTable \t cls
//         \t stateMin \t stateMax \t collisionRLE \t boundingRLE \t blocksMotionRLE
//    形状分类 E=空 / F=整格 / P=部分（EmptyBlockGetter + CollisionContext.empty()）。
//
//  输出 B（TSV，4 列；仅当传入请求文件时）：
//    # bsp=<n>
//    idx \t stateCount \t truthRLE      truthRLE = "count:0/1,..."（按 state id 升序）
//
//  用法：
//    BlockPropsProbe <props.tsv> [<bsp_requests.tsv> <bsp_truth.tsv>]
//    bsp_requests.tsv 每行：`minecraft:block_name\tabc=1\tdef=true`（属性名=字符串值）
// ============================================================================
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

@SuppressWarnings("deprecation")
public final class BlockPropsProbe {

    public static void main(final String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // CollisionContext.empty() 必须在 bootStrap 之后局部取得：写成 static 字段会
        // 让类初始化早于 bootstrap（ItemStack→Item→BuiltInRegistries 提前注册 → 崩）。
        final CollisionContext emptyContext = CollisionContext.empty();

        if (args.length != 1 && args.length != 3) {
            throw new IllegalArgumentException(
                    "用法：BlockPropsProbe <props.tsv> [<bsp_requests.tsv> <bsp_truth.tsv>]");
        }
        writeProps(args[0], emptyContext);
        if (args.length == 3) {
            writeBspTruth(args[1], args[2]);
        }
    }

    // ------------------------------------------------------------------
    //  A) 方块/state 属性
    // ------------------------------------------------------------------
    private static void writeProps(final String outPath,
                                   final CollisionContext emptyContext) throws IOException {
        final StringBuilder out = new StringBuilder(1 << 19);
        final int blockCount = BuiltInRegistries.BLOCK.size();

        final List<BlockState> allStates = new ArrayList<>(29671);
        for (final Block block : BuiltInRegistries.BLOCK) {
            allStates.addAll(block.getStateDefinition().getPossibleStates());
        }
        final int stateTotal = allStates.size();
        final int[] stateIds = new int[stateTotal];
        for (int i = 0; i < stateTotal; i++) {
            stateIds[i] = Block.getId(allStates.get(i));
            if (stateIds[i] != i) {
                throw new IllegalStateException(
                        "state id 与注册序不一致 @" + i + " -> " + stateIds[i]);
            }
        }
        if (stateTotal != 29671) {
            throw new IllegalStateException("state 总数 " + stateTotal + " != 29671");
        }

        out.append("# version=1.21.11 blocks=").append(blockCount)
           .append(" states=").append(stateTotal).append('\n');

        int cursor = 0;
        for (final Block block : BuiltInRegistries.BLOCK) {
            final String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
            final BlockState defaultState = block.defaultBlockState();
            final boolean ignited = defaultState.ignitedByLava();
            final boolean hasCollision = block.hasCollision;

            final Optional<ResourceKey<LootTable>> table = block.getLootTable();
            final String lootKey = table.isPresent()
                    ? "data/minecraft/loot_table/" + table.get().identifier().getPath() + ".json"
                    : "-";

            boolean dropsOverride;
            try {
                block.getClass().getDeclaredMethod(
                        "getDrops", BlockState.class, LootParams.Builder.class);
                dropsOverride = true;
            } catch (NoSuchMethodException e) {
                dropsOverride = false;
            }

            final int stateMin = stateIds[cursor];
            int n = 0;
            final List<MapRow> rows = new ArrayList<>();
            while (cursor + n < stateTotal) {
                final BlockState state = allStates.get(cursor + n);
                if (!state.getBlock().equals(block)) {
                    break;
                }
                final int id = stateIds[cursor + n];
                if (n > 0 && id != stateIds[cursor + n - 1] + 1) {
                    throw new IllegalStateException(name + " 的 state id 不连续：" + id);
                }
                rows.add(new MapRow(
                        shapeCategory(state.getCollisionShape(
                                EmptyBlockGetter.INSTANCE, BlockPos.ZERO, emptyContext)),
                        shapeCategory(state.getShape(
                                EmptyBlockGetter.INSTANCE, BlockPos.ZERO, emptyContext)),
                        state.blocksMotion()));
                n++;
            }
            if (n == 0) {
                throw new IllegalStateException(name + " 没有 state");
            }
            final int stateMax = stateIds[cursor + n - 1];
            out.append(name).append('\t')
               .append(ignited ? 1 : 0).append('\t')
               .append(hasCollision ? 1 : 0).append('\t')
               .append(dropsOverride ? 1 : 0).append('\t')
               .append(lootKey).append('\t')
               .append(block.getClass().getName()).append('\t')
               .append(stateMin).append('\t')
               .append(stateMax).append('\t')
               .append(rle(rows, 0)).append('\t')
               .append(rle(rows, 1)).append('\t')
               .append(rle(rows, 2))
               .append('\n');
            cursor += n;
        }
        if (cursor != stateTotal) {
            throw new IllegalStateException("state 游标未走完：" + cursor + "/" + stateTotal);
        }
        // 写文件而不是 stdout：Paper 的 log4j 会把 System.out 重定向并逐行加
        // `[时间 INFO]: [STDOUT]: ` 前缀，会让 TSV 解析失败。
        write(outPath, out);
    }

    // ------------------------------------------------------------------
    //  B) block_state_property 条件的逐 state 真值
    // ------------------------------------------------------------------
    private static void writeBspTruth(final String reqPath,
                                      final String outPath) throws IOException {
        final List<String> lines = Files.readAllLines(Path.of(reqPath), StandardCharsets.UTF_8);
        final StringBuilder out = new StringBuilder(1 << 16);
        out.append("# bsp=").append(lines.size()).append('\n');
        for (int idx = 0; idx < lines.size(); idx++) {
            final String line = lines.get(idx).trim();
            if (line.isEmpty()) {
                continue;
            }
            final String[] cols = line.split("\t");
            final Identifier id = Identifier.parse(cols[0]);
            final Block block = BuiltInRegistries.BLOCK.getValue(id);
            if (block == null) {
                throw new IllegalStateException("未知方块：" + cols[0]);
            }
            final LinkedHashMap<String, String> props = new LinkedHashMap<>();
            for (int i = 1; i < cols.length; i++) {
                final int eq = cols[i].indexOf('=');
                if (eq <= 0) {
                    throw new IllegalStateException("属性请求格式错误：" + cols[i]);
                }
                props.put(cols[i].substring(0, eq), cols[i].substring(eq + 1));
            }
            final List<BlockState> states = block.getStateDefinition().getPossibleStates();
            final StringBuilder rle = new StringBuilder();
            String prev = null;
            int count = 0;
            for (final BlockState state : states) {
                final boolean truth = matchesProperties(state, props);
                final String bit = truth ? "1" : "0";
                if (bit.equals(prev)) {
                    count++;
                } else {
                    if (prev != null) {
                        rle.append(count).append(':').append(prev).append(',');
                    }
                    prev = bit;
                    count = 1;
                }
            }
            rle.append(count).append(':').append(prev);
            out.append(idx).append('\t').append(states.size()).append('\t')
               .append(rle).append('\n');
        }
        write(outPath, out);
    }

    /** 逐属性匹配（vanilla BlockStateProperty 语义：属性名不存在 → false）。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean matchesProperties(final BlockState state,
                                             final LinkedHashMap<String, String> props) {
        for (final var e : props.entrySet()) {
            Property<?> property = null;
            for (final Property<?> candidate : state.getProperties()) {
                if (candidate.getName().equals(e.getKey())) {
                    property = candidate;
                    break;
                }
            }
            if (property == null) {
                return false;
            }
            final Optional<? extends Comparable<?>> parsed =
                    ((Property) property).getValue(e.getValue());
            if (!parsed.isPresent()) {
                return false;
            }
            if (!state.getValue(property).equals(parsed.get())) {
                return false;
            }
        }
        return true;
    }

    /** 形状三分类（单个 state）。 */
    private static String shapeCategory(final VoxelShape shape) {
        if (shape.isEmpty()) {
            return "E";
        }
        final List<AABB> boxes = shape.toAabbs();
        if (boxes.size() == 1) {
            final AABB b = boxes.get(0);
            if (b.minX == 0.0 && b.minY == 0.0 && b.minZ == 0.0
                    && b.maxX == 1.0 && b.maxY == 1.0 && b.maxZ == 1.0) {
                return "F";
            }
        }
        return "P";
    }

    /** RLE：`count:value,count:value,...`（同一连续值合并，按 state id 升序）。 */
    private static String rle(final List<MapRow> rows, final int field) {
        final StringBuilder sb = new StringBuilder();
        String prev = null;
        int count = 0;
        for (final MapRow r : rows) {
            final String v = field == 0 ? r.collision : field == 1 ? r.bounding
                    : (r.motion ? "1" : "0");
            if (v.equals(prev)) {
                count++;
            } else {
                if (prev != null) {
                    sb.append(count).append(':').append(prev).append(',');
                }
                prev = v;
                count = 1;
            }
        }
        sb.append(count).append(':').append(prev);
        return sb.toString();
    }

    private static void write(final String path, final StringBuilder text) throws IOException {
        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(
                Files.newOutputStream(Path.of(path)), StandardCharsets.UTF_8))) {
            pw.print(text);
        }
    }

    private static final class MapRow {
        final String collision;
        final String bounding;
        final boolean motion;

        MapRow(final String collision, final String bounding, final boolean motion) {
            this.collision = collision;
            this.bounding = bounding;
            this.motion = motion;
        }
    }

    private BlockPropsProbe() {
    }
}
