package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import com.mcchajian.rt.store.StoreView;

/**
 * 命令层（{@code /setblock}、{@code /fill}）的方块与方块状态解析。
 *
 * <p><b>数据源（全部是真实注册表，不猜值）</b>：
 * <ul>
 *   <li>方块 id → {@link Material#matchMaterial(String)} + {@link BlockRegistry#blockIndexOfDirect}
 *       （只接受真实方块；物品别名如 {@code redstone} 不算方块 id，与 vanilla 方块参数一致）；</li>
 *   <li>方块名 → 默认 state：{@link BlockRegistry#defaultState(int)}（C++ default state 表）；</li>
 *   <li>{@code [prop=val,...]} 属性：用宿主已注册的 {@link NativeBridge#blockStateString(int)}
 *       枚举该方块 state 区间内的规范字符串，建立"属性组合 → stateId"目录；
 *       属性是否存在/取值是否合法、合并默认值后的 state 全部来自注册表真实数据。
 *       因此不新增 JNI，也不从外部数据文件硬编码属性表。</li>
 * </ul>
 *
 * <p><b>属性语义</b>：与 vanilla {@code BlockStateArgument} 一致 —— 未写出的属性取该方块的
 * <b>默认 state</b> 值，再覆盖显式给出的属性；不是取区间最小 state。
 *
 * <p>纯 JVM（无宿主注册表表）下本类对任何方块解析给出明确错误，不返回假 state。
 */
public final class BlockStates {

    private BlockStates() {
    }

    /** 方块/属性解析失败（message 为可直接回给命令发送者的 vanilla 风格文案）。 */
    public static final class BlockStateException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public BlockStateException(final String message) {
            super(message);
        }
    }

    /** 位置装载状态（命令层据此给出 vanilla 的 out-of-world / not-loaded 错误）。 */
    public enum LoadState {
        LOADED,
        NOT_LOADED,
        OUT_OF_WORLD
    }

    /** 一次成功解析的方块（state + 原始元数据）。 */
    public static final class Resolved {
        public final int state;
        public final int blockIndex;
        public final Material material;
        /** 小写、无命名空间的方块 id（如 {@code oak_stairs}）。 */
        public final String blockId;
        /** 显式给出的属性（可能为空；不可变）。 */
        public final Map<String, String> requestedProps;

        Resolved(final int state, final int blockIndex, final Material material,
                 final String blockId, final Map<String, String> requestedProps) {
            this.state = state;
            this.blockIndex = blockIndex;
            this.material = material;
            this.blockId = blockId;
            this.requestedProps = requestedProps;
        }
    }

    /** 某方块 state 区间内的一条真实状态。 */
    private static final class StateEntry {
        final int state;
        final Map<String, String> props;

        StateEntry(final int state, final Map<String, String> props) {
            this.state = state;
            this.props = props;
        }
    }

    /** 某方块的状态目录（按需构建一次，之后 O(1) 查询）。 */
    private static final class Catalog {
        final int blockIndex;
        final String blockId;
        final List<StateEntry> entries;
        final Map<Integer, StateEntry> byState;
        final Map<String, LinkedHashSet<String>> valuesByProp;

        Catalog(final int blockIndex, final String blockId, final List<StateEntry> entries) {
            this.blockIndex = blockIndex;
            this.blockId = blockId;
            this.entries = entries;
            this.byState = new HashMap<>(entries.size() * 2 + 1);
            this.valuesByProp = new LinkedHashMap<>();
            for (final StateEntry entry : entries) {
                byState.put(entry.state, entry);
                for (final Map.Entry<String, String> p : entry.props.entrySet()) {
                    valuesByProp.computeIfAbsent(p.getKey(), k -> new LinkedHashSet<>())
                            .add(p.getValue());
                }
            }
        }
    }

    private static final Object LOCK = new Object();
    private static int[] minStateOfBlock;
    private static int[] maxStateOfBlock;
    private static final Map<Integer, Catalog> CATALOGS = new HashMap<>();
    private static volatile List<String> blockNamesCache;

    // ==================================================================
    //  环境可用性（先判 env，避免在纯 JVM 里触发 BlockRegistry 类初始化失败）
    // ==================================================================

    /**
     * 真实注册表表是否可用：宿主在 JVM 创建前导出 {@code MCCHAJIAN_REG_TABLE} 与
     * {@code MCCHAJIAN_DEFAULT_STATE} 地址（缺失 = 纯 JVM，不加载 {@link BlockRegistry}
     * 以避免触发其 fail-fast 类初始化失败）。
     */
    public static boolean registryAvailable() {
        final String table = System.getenv("MCCHAJIAN_REG_TABLE");
        final String defaults = System.getenv("MCCHAJIAN_DEFAULT_STATE");
        return table != null && !table.trim().isEmpty()
                && defaults != null && !defaults.trim().isEmpty();
    }

    private static void requireRegistry() {
        if (!registryAvailable()) {
            throw new BlockStateException(
                    "Block registry is not available (MCCHAJIAN_REG_TABLE / MCCHAJIAN_DEFAULT_STATE "
                            + "not exported: not running inside the AstriumCore host; refusing to guess block state)");
        }
    }

    // ==================================================================
    //  解析
    // ==================================================================

    /**
     * 解析 {@code <block>[prop=val,...]}。
     *
     * @param token 原始参数（如 {@code stone}、{@code minecraft:oak_stairs[facing=east,half=top]}）
     * @return 解析结果（state 为真实注册表 state）
     * @throws BlockStateException 方块/属性非法、数据源不可用
     */
    public static Resolved resolve(final String token) {
        return resolveInternal(token, false);
    }

    /**
     * 解析 {@code /fill ... replace <filter>} 的过滤方块（支持 {@code <block>[props]}；
     * 标签 {@code #tag} 与 NBT 谓词在本运行时没有数据源，明确拒绝）。
     */
    public static Resolved resolveFilter(final String token) {
        final String raw = (token == null) ? "" : token.trim();
        if (raw.startsWith("#")) {
            throw new BlockStateException(
                    "Block tag predicates are not supported in this runtime (no block tag data source); "
                            + "specify a block id instead of '" + raw + "'");
        }
        return resolveInternal(token, true);
    }

    private static Resolved resolveInternal(final String token, final boolean filter) {
        final String raw = (token == null) ? "" : token.trim();
        if (raw.isEmpty()) {
            throw new BlockStateException("Unknown block type ''");
        }
        String blockToken;
        String propsToken = null;
        final int open = raw.indexOf('[');
        if (open >= 0) {
            if (!raw.endsWith("]")) {
                throw new BlockStateException("Expected closing ] for block state properties");
            }
            blockToken = raw.substring(0, open).trim();
            propsToken = raw.substring(open + 1, raw.length() - 1);
            if (raw.indexOf('[', open + 1) >= 0) {
                throw new BlockStateException("Expected closing ] for block state properties");
            }
        } else {
            blockToken = raw;
        }
        if (blockToken.startsWith("#")) {
            throw new BlockStateException(
                    "Block tags are not allowed here; only actual blocks are (got '" + blockToken + "')");
        }
        if (blockToken.indexOf('{') >= 0 || raw.indexOf('{') >= 0) {
            throw new BlockStateException(filter
                    ? "Block predicate NBT is not supported in this runtime; specify a block id"
                    : "Block NBT is not supported in this runtime; specify a block id");
        }
        String lower = blockToken.toLowerCase(Locale.ROOT);
        if (lower.startsWith("minecraft:")) {
            lower = lower.substring("minecraft:".length());
        }
        if (lower.indexOf(':') >= 0) {
            // 带命名空间的 id：可能是模组方块。查 C++ 运行时方块表 —— 命中说明它真的进了世界层，
            // 按它的默认 state 解析；未命中才按原版路径报 Unknown。
            // 原版 id 剥掉 minecraft: 后不含 ':'，永远走不到这里，行为逐字不变。
            final int runtimeIndex = com.mcchajian.rt.NativeBridge.regFindRuntimeBlock(lower);
            if (runtimeIndex > 0) {
                // 第 34 轮：模组方块支持真实属性组合 → 精确 state（默认 state 属性为基准合并；
                // 未知属性/未知值回退默认 state，保持既有模板/命令兼容）。
                final Map<String, String> requested = parseProps(propsToken, lower);
                final String stateToken = requested.isEmpty() ? null
                        : joinProps(requested);
                int state = com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockStateFor(lower, stateToken);
                if (state <= 0) {
                    state = com.mcchajian.rt.NativeBridge
                            .regRuntimeDefaultState(runtimeIndex);
                }
                if (state <= 0) {
                    throw new BlockStateException("Block '" + blockToken
                            + "' is registered but has no usable default state");
                }
                final Map<String, String> actual = com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockStatePropsMap(state);
                // material 只能是 null：运行时 state 无法反查 Bukkit Material，伪造一个 AIR
                // 会让 isAir() 之类误判。SetBlockCommand 只用 state，不读 material。
                return new Resolved(state, runtimeIndex, null, lower,
                        actual != null ? actual : Collections.<String, String>emptyMap());
            }
            throw new BlockStateException("Unknown block type '" + blockToken + "'");
        }
        if (lower.isEmpty()) {
            throw new BlockStateException("Unknown block type '" + blockToken + "'");
        }
        final Material material;
        try {
            material = Material.matchMaterial(lower);
        } catch (final RuntimeException invalid) {
            throw new BlockStateException("Unknown block type '" + blockToken + "'");
        }
        if (material == null) {
            throw new BlockStateException("Unknown block type '" + blockToken + "'");
        }
        requireRegistry();
        final int blockIndex;
        try {
            blockIndex = BlockRegistry.blockIndexOfDirect(material);
        } catch (final RuntimeException | LinkageError broken) {
            throw new BlockStateException("Block registry is not usable: " + broken.getMessage());
        }
        if (blockIndex < 0) {
            // 物品材料（不是方块 id）或无注册表映射：vanilla 方块参数同样拒绝。
            throw new BlockStateException("Unknown block type '" + blockToken + "'");
        }
        final String blockId = material.name().toLowerCase(Locale.ROOT);
        final Map<String, String> requested = parseProps(propsToken, blockId);
        if (requested.isEmpty()) {
            final int state = BlockRegistry.defaultState(blockIndex);
            return new Resolved(state, blockIndex, material, blockId,
                    Collections.<String, String>emptyMap());
        }
        final Catalog catalog = catalog(blockIndex, blockId);
        for (final Map.Entry<String, String> req : requested.entrySet()) {
            final String key = req.getKey();
            final String value = req.getValue();
            final LinkedHashSet<String> allowed = catalog.valuesByProp.get(key);
            if (allowed == null) {
                throw new BlockStateException("Block " + blockId + " does not have property '" + key + "'");
            }
            if (!allowed.contains(value)) {
                throw new BlockStateException("Block " + blockId + " does not accept '" + value
                        + "' for " + key + " property");
            }
        }
        // 默认 state 的属性为基准，再覆盖显式属性（vanilla BlockStateArgument 语义）。
        final int defaultState = BlockRegistry.defaultState(blockIndex);
        StateEntry base = catalog.byState.get(defaultState);
        if (base == null && !catalog.entries.isEmpty()) {
            base = catalog.entries.get(0);
        }
        final Map<String, String> merged = new LinkedHashMap<>();
        if (base != null) {
            merged.putAll(base.props);
        }
        merged.putAll(requested);
        for (final StateEntry entry : catalog.entries) {
            if (entry.props.equals(merged)) {
                return new Resolved(entry.state, blockIndex, material, blockId,
                        Collections.unmodifiableMap(new LinkedHashMap<>(requested)));
            }
        }
        throw new BlockStateException("Block " + blockId
                + " does not accept the requested property values");
    }

    /** 属性表 → 规范 token（按 key 排序；供模组方块 state 查找）。 */
    private static String joinProps(final Map<String, String> props) {
        final StringBuilder sb = new StringBuilder();
        for (final Map.Entry<String, String> e : new java.util.TreeMap<>(props).entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /**
     * 任意 state 的方块属性表（只读）：运行时模组 state 从 RealShadowRuntime 取；原版 state 从
     * 真实注册表目录取。未知/不可用返回空表（调用方按"无属性上下文"处理）。
     */
    public static Map<String, String> statePropsOf(final int state) {
        try {
            final Map<String, String> runtime = com.mcchajian.rt.mixin.RealShadowRuntime
                    .runtimeBlockStatePropsMap(state);
            if (runtime != null) {
                return runtime;
            }
        } catch (final RuntimeException | LinkageError ignored) {
            // fall through to vanilla catalog
        }
        try {
            if (!registryAvailable()) {
                return Collections.emptyMap();
            }
            final Material material = BlockRegistry.materialOfState(state);
            if (material == null || material == Material.AIR) {
                return Collections.emptyMap();
            }
            final int blockIndex = BlockRegistry.blockIndexOfDirect(material);
            if (blockIndex < 0) {
                return Collections.emptyMap();
            }
            final String blockId = material.name().toLowerCase(Locale.ROOT);
            final Catalog catalog = catalog(blockIndex, blockId);
            final StateEntry entry = catalog.byState.get(state);
            return entry == null ? Collections.emptyMap() : entry.props;
        } catch (final RuntimeException | LinkageError ignored) {
            return Collections.emptyMap();
        }
    }

    /**
     * 该 state 的方块属性是否<b>已知</b>（第 34 轮）：运行时模组 state 只有真实镜像了属性
     * 组合（shadow StateDefinition 非空）才为 true；shadow StateDefinition 为空壳的模组方块
     * 返回 false（调用方据此回退自身物品而不是把 block_state_property 当成"不匹配 → 空掉落"）。
     * 原版 state 由注册表目录判定。
     */
    public static boolean statePropsKnown(final int state) {
        try {
            if (com.mcchajian.rt.mixin.RealShadowRuntime.runtimeBlockStatePropsMap(state) != null) {
                return true;
            }
            if (com.mcchajian.rt.mixin.RealShadowRuntime.runtimeBlockIdForState(state) != null) {
                return false;  // 运行时模组方块但无属性表（shell StateDefinition）
            }
        } catch (final RuntimeException | LinkageError ignored) {
            // fall through
        }
        try {
            if (!registryAvailable()) {
                return false;
            }
            final Material material = BlockRegistry.materialOfState(state);
            if (material == null || material == Material.AIR) {
                return false;
            }
            final int blockIndex = BlockRegistry.blockIndexOfDirect(material);
            if (blockIndex < 0) {
                return false;
            }
            final Catalog catalog = catalog(blockIndex, material.name().toLowerCase(Locale.ROOT));
            return catalog.byState.containsKey(state);
        } catch (final RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 解析 {@code k=v,k2=v2}（允许空白；属性名/值按 vanilla 小写化）。 */
    private static Map<String, String> parseProps(final String propsToken, final String blockId) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (propsToken == null || propsToken.trim().isEmpty()) {
            return out;
        }
        for (final String rawPart : propsToken.split(",", -1)) {
            final String part = rawPart.trim();
            if (part.isEmpty()) {
                throw new BlockStateException("Expected a property for block " + blockId);
            }
            final int eq = part.indexOf('=');
            if (eq < 0) {
                throw new BlockStateException("Expected value for property '" + part.trim()
                        + "' on block " + blockId);
            }
            final String key = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            final String value = part.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
            if (key.isEmpty()) {
                throw new BlockStateException("Expected value for property '" + part.trim()
                        + "' on block " + blockId);
            }
            if (value.isEmpty()) {
                throw new BlockStateException("Expected value for property '" + key
                        + "' on block " + blockId);
            }
            if (out.containsKey(key)) {
                throw new BlockStateException("Property '" + key
                        + "' can only be set once for block " + blockId);
            }
            out.put(key, value);
        }
        return out;
    }

    // ==================================================================
    //  state 目录（属性组合 → state；来自 blockStateString 真实注册表）
    // ==================================================================

    private static void ensureRanges() {
        if (minStateOfBlock != null) {
            return;
        }
        final int blockCount;
        final int stateCount;
        try {
            blockCount = BlockRegistry.BLOCK_COUNT;
            stateCount = BlockRegistry.STATE_COUNT;
        } catch (final RuntimeException | LinkageError broken) {
            throw new BlockStateException("Block registry is not usable: " + broken.getMessage());
        }
        final int[] mins = new int[blockCount];
        final int[] maxs = new int[blockCount];
        java.util.Arrays.fill(mins, -1);
        java.util.Arrays.fill(maxs, -1);
        for (int state = 0; state < stateCount; state++) {
            final int block = BlockRegistry.blockOfState(state);
            if (block < 0 || block >= blockCount) {
                continue;
            }
            if (mins[block] < 0) {
                mins[block] = state;
            }
            maxs[block] = state;
        }
        minStateOfBlock = mins;
        maxStateOfBlock = maxs;
    }

    private static Catalog catalog(final int blockIndex, final String blockId) {
        synchronized (LOCK) {
            final Catalog cached = CATALOGS.get(blockIndex);
            if (cached != null) {
                return cached;
            }
            ensureRanges();
            final int min = minStateOfBlock[blockIndex];
            final int max = maxStateOfBlock[blockIndex];
            if (min < 0 || max < min) {
                throw new BlockStateException("Block " + blockId
                        + " has no registered states (block registry table mismatch)");
            }
            final List<StateEntry> entries = new ArrayList<>(max - min + 1);
            for (int state = min; state <= max; state++) {
                final String canonical = stateString(state);
                if (canonical == null) {
                    continue;
                }
                entries.add(new StateEntry(state, parseCanonicalProps(canonical)));
            }
            if (entries.isEmpty()) {
                throw new BlockStateException("Block " + blockId
                        + " has no readable block states (blockStateString returned no data)");
            }
            final Catalog created = new Catalog(blockIndex, blockId, entries);
            CATALOGS.put(blockIndex, created);
            return created;
        }
    }

    /** 读某 state 的规范字符串（真实注册表）；宿主未绑定时明确报错。 */
    private static String stateString(final int state) {
        try {
            return NativeBridge.blockStateString(state);
        } catch (final UnsatisfiedLinkError unbound) {
            throw new BlockStateException(
                    "Block state property resolution requires a running host "
                            + "(native blockStateString is not bound)");
        } catch (final RuntimeException failed) {
            throw new BlockStateException("Block state registry read failed: " + failed.getMessage());
        }
    }

    /**
     * 解析规范字符串 {@code minecraft:name[k=v,...]} 的属性部分。
     * 与 native {@code mc_reg_state_string} 的输出格式一一对应。
     */
    private static Map<String, String> parseCanonicalProps(final String canonical) {
        final int open = canonical.indexOf('[');
        if (open < 0) {
            return Collections.emptyMap();
        }
        int close = canonical.lastIndexOf(']');
        if (close < open) {
            close = canonical.length();
        }
        final String body = canonical.substring(open + 1, close);
        if (body.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String part : body.split(",")) {
            final int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            out.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * 过滤方块是否匹配当前 state（{@code /fill ... replace <filter>}）：
     * 方块 id 必须相同；过滤方块带属性时，显式属性必须与当前 state 的属性逐一相等
     * （未写出的属性不参与过滤，与 vanilla BlockPredicate 语义一致）。
     */
    public static boolean matches(final Resolved filter, final int currentState) {
        if (filter == null) {
            return true;
        }
        if (BlockRegistry.blockOfState(currentState) != filter.blockIndex) {
            return false;
        }
        if (filter.requestedProps.isEmpty()) {
            return true;
        }
        final Catalog catalog;
        synchronized (LOCK) {
            catalog = CATALOGS.get(filter.blockIndex);
        }
        if (catalog == null) {
            return false;
        }
        final StateEntry entry = catalog.byState.get(currentState);
        if (entry == null) {
            return false;
        }
        for (final Map.Entry<String, String> req : filter.requestedProps.entrySet()) {
            if (!Objects.equals(entry.props.get(req.getKey()), req.getValue())) {
                return false;
            }
        }
        return true;
    }

    // ==================================================================
    //  空气 / 位置装载 / 掉落
    // ==================================================================

    /** 空气方块的注册表默认 state（host 环境 = 0；数据源 = 注册表 air 默认 state）。 */
    public static int airState() {
        if (!registryAvailable()) {
            return 0;
        }
        try {
            return BlockRegistry.defaultState(BlockRegistry.airBlockIndex());
        } catch (final RuntimeException | LinkageError broken) {
            return 0;
        }
    }

    /** 该 state 是否空气（vanilla 空块判定：air / cave_air / void_air）。 */
    public static boolean isAir(final int state) {
        if (state == 0) {
            return true;
        }
        // 运行时模组方块 state（>= 原版状态空间）在 BlockRegistry 里越界会被 materialOfState
        // 归成 Material.AIR；先查运行时 state→id 表避免把模组方块误判为空气（否则
        // /setblock ... destroy 会跳过模组方块的掉落）。
        try {
            if (com.mcchajian.rt.mixin.RealShadowRuntime.runtimeBlockIdForState(state) != null) {
                return false;
            }
        } catch (final RuntimeException | LinkageError ignored) {
            // 运行时映射不可用：继续原版判定
        }
        if (!registryAvailable()) {
            return false;
        }
        try {
            final Material material = BlockRegistry.materialOfState(state);
            return material == Material.AIR || material == Material.CAVE_AIR
                    || material == Material.VOID_AIR;
        } catch (final RuntimeException | LinkageError broken) {
            return false;
        }
    }

    /**
     * 方块坐标是否在已装载区域内（供命令给出 vanilla 的 out-of-world / not-loaded 文案）。
     * 不依赖 {@code World#isChunkLoaded}（该 API 在本运行时是 UOE）。
     */
    public static LoadState loadState(final World world, final int x, final int y, final int z) {
        int minY = -64;
        int maxY = 320;
        if (world instanceof McWorld) {
            try {
                minY = ((McWorld) world).getMinHeight();
                maxY = ((McWorld) world).getMaxHeight();
            } catch (final RuntimeException ignored) {
                // 保持 vanilla 1.21 世界高度常量
            }
        }
        if (y < minY || y >= maxY) {
            return LoadState.OUT_OF_WORLD;
        }
        if (StoreView.isAttached()) {
            // 第 134 轮：以权威 store 的真实已加载区块为准（含负坐标 / 非零原点 /
            // forceload / 懒加载区块）。旧实现用启动时 StoreView 静态矩形（默认 16 chunk、
            // 原点 (0,0)），会误拒负坐标与动态装载区块（/fill、/place 报 not loaded）。
            try {
                return NativeBridge.storeChunkLoaded(x >> 4, z >> 4) > 0
                        ? LoadState.LOADED : LoadState.NOT_LOADED;
            } catch (final LinkageError | RuntimeException ignored) {
                // 旧 native 未绑定新 JNI：退化为启动视图范围（仍按真实 origin/尺寸）。
                final long cxl = (long) (x >> 4);
                final long czl = (long) (z >> 4);
                if (cxl < 0L || czl < 0L
                        || cxl >= StoreView.chunksX() || czl >= StoreView.chunksZ()) {
                    return LoadState.NOT_LOADED;
                }
                return LoadState.LOADED;
            }
        }
        // 未挂载 store：仅 64³ 覆盖层（纯 JVM / 非 store-attach 场景）。
        if (x < 0 || x >= 64 || z < 0 || z >= 64 || y < 0 || y >= 64) {
            return LoadState.NOT_LOADED;
        }
        return LoadState.LOADED;
    }

    /**
     * 位置装载校验：返回 null 表示可写；否则返回 vanilla 风格错误文案
     * （{@code That position is out of this world!} / {@code That position is not loaded}）。
     */
    public static String positionError(final World world, final int x, final int y, final int z) {
        switch (loadState(world, x, y, z)) {
            case OUT_OF_WORLD:
                return "That position is out of this world!";
            case NOT_LOADED:
                return "That position is not loaded";
            default:
                return null;
        }
    }

    /**
     * 在 (x,y,z) 生成"被替换方块的掉落物"（真实 ITEMDROP 实体，经
     * {@link World#dropItemNaturally(Location, ItemStack)}）。
     *
     * <p>与现有玩家破块掉落同一语义：可掉落方块 → 其自身物品（{@link ItemRegistryIds#idOf}）；
     * 无 item 形态（如空气/无物品映射）→ 不生成，返回 false（不伪造物品）。
     *
     * @return true 已生成掉落物；false 该方块无掉落物
     * @throws BlockStateException 掉落物表已满 / 侧车未挂载（明确失败，不静默丢物品）
     */
    /**
     * 方块 state → 方块 id（仅原版可反查：{@code minecraft:<material>}）；模组方块无 Java
     * 侧反向名称表返回 null（破坏掉落回退自身物品）。
     */
    public static String blockIdOfState(final int state) {
        try {
            final String modId = com.mcchajian.rt.mixin.RealShadowRuntime
                    .runtimeBlockIdForState(state);
            if (modId != null && !modId.isEmpty()) {
                return modId;
            }
        } catch (final RuntimeException | LinkageError ignored) {
            // 运行时映射不可用：继续原版路径
        }
        try {
            final Material material = BlockRegistry.materialOfState(state);
            if (material != null && material.isBlock()) {
                final org.bukkit.NamespacedKey key = material.getKey();
                if (key != null) {
                    return key.toString();
                }
            }
        } catch (final RuntimeException | LinkageError ignored) {
            // 注册表不可用：回退自身物品路径
        }
        return null;
    }

    /**
     * 真实战利品表掉落：先按方块 id（{@code data/<ns>/loot_table/blocks/<path>.json}，数据包 +
     * 模组 jar）求值并逐栈生成真实掉落物；表不存在或含不支持字段时回退到
     * {@link #dropBlock(World, int, int, int, int)}（方块自身物品，不静默丢掉落）。
     */
    public static boolean dropBlock(final World world, final int x, final int y, final int z,
                                    final int oldState, final String blockId) {
        if (blockId != null && !blockId.isEmpty()) {
            final String id = blockId.indexOf(':') >= 0 ? blockId : "minecraft:" + blockId;
            try {
                // 第 34 轮：带入被破坏方块的真实 state 属性（block_state_property / match_tool /
                // table_bonus）；命令 destroy 无工具上下文（空手语义：无时运/精准采集）。
                final java.util.Map<String, String> props = statePropsOf(oldState);
                final boolean propsKnown = statePropsKnown(oldState);
                final java.util.List<org.bukkit.inventory.ItemStack> loot =
                        com.mcchajian.rt.command.LootTables.evaluateBlock(id, props, null,
                                propsKnown);
                if (loot != null) {
                    int spawned = 0;
                    for (final org.bukkit.inventory.ItemStack stack : loot) {
                        if (stack == null || stack.isEmpty()) {
                            continue;
                        }
                        world.dropItemNaturally(
                                new Location(world, x + 0.5d, y + 0.5d, z + 0.5d), stack);
                        spawned++;
                    }
                    return spawned > 0;
                }
            } catch (final RuntimeException | LinkageError ignored) {
                // 表存在但含不支持字段（如 block_state_property/table_bonus）：回退自身物品。
            }
        }
        return dropBlock(world, x, y, z, oldState);
    }

    public static boolean dropBlock(final World world, final int x, final int y, final int z,
                                    final int oldState) {
        // 运行时模组方块：无表/表不支持时的自身物品回退（同名模组物品；无物品则不产出）。
        try {
            final String modId = com.mcchajian.rt.mixin.RealShadowRuntime
                    .runtimeBlockIdForState(oldState);
            if (modId != null && !modId.isEmpty()) {
                final int runtimeItem = com.mcchajian.rt.inventory.ModItemRegistry
                        .runtimeIdFor(modId);
                if (runtimeItem > 0) {
                    world.dropItemNaturally(
                            new Location(world, x + 0.5d, y + 0.5d, z + 0.5d),
                            org.bukkit.inventory.ItemStack.modItem(modId, runtimeItem, 1));
                    return true;
                }
                return false;
            }
        } catch (final RuntimeException | LinkageError ignored) {
            // 运行时映射/物品表不可用：继续原版路径
        }
        final Material material;
        try {
            material = BlockRegistry.materialOfState(oldState);
        } catch (final RuntimeException | LinkageError broken) {
            throw new BlockStateException("Block registry is not usable for item drop: "
                    + broken.getMessage());
        }
        if (material == null || material == Material.AIR || material == Material.CAVE_AIR
                || material == Material.VOID_AIR) {
            return false;
        }
        final int itemId;
        try {
            itemId = ItemRegistryIds.idOf(material);
        } catch (final RuntimeException | LinkageError broken) {
            throw new BlockStateException("Item registry is not usable for item drop: "
                    + broken.getMessage());
        }
        if (itemId <= 0) {
            return false;
        }
        try {
            world.dropItemNaturally(new Location(world, x + 0.5d, y + 0.5d, z + 0.5d),
                    new ItemStack(material, 1));
            return true;
        } catch (final RuntimeException | LinkageError failed) {
            throw new BlockStateException("could not spawn item drop: " + failed.getMessage());
        }
    }

    // ==================================================================
    //  Tab 补全候选：真实方块 id 列表（按 Material × 注册表映射反推）
    // ==================================================================

    /** 全部真实方块 id（小写、字典序；缓存一次）。注册表不可用时返回空列表。 */
    public static List<String> blockNames() {
        List<String> cached = blockNamesCache;
        if (cached != null) {
            return cached;
        }
        if (!registryAvailable()) {
            return Collections.emptyList();
        }
        try {
            final List<String> out = new ArrayList<>(BlockRegistry.BLOCK_COUNT);
            for (final Material material : Material.values()) {
                if (material == null) {
                    continue;
                }
                if (BlockRegistry.blockIndexOfDirect(material) >= 0) {
                    out.add(material.name().toLowerCase(Locale.ROOT));
                }
            }
            out.sort(String::compareTo);
            cached = Collections.unmodifiableList(out);
            blockNamesCache = cached;
            return cached;
        } catch (final RuntimeException | LinkageError broken) {
            return Collections.emptyList();
        }
    }
}
